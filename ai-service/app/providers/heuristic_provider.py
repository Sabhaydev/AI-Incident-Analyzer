"""Offline, deterministic analysis provider.

Used when no LLM credentials are configured, or as the fallback when the LLM fails. It applies the same causal
reasoning the prompt asks the model for (upstream + earliest failure, trace order, causal keywords) and turns the
retrieved runbook steps into recommendations, so the platform remains useful without a model.
"""

from __future__ import annotations

import re
from collections import Counter, defaultdict
from typing import Any

from ..schemas import AnalyzeRequest, EventIn, KnowledgeIn
from .base import ProviderResult

_CAUSAL = re.compile(
    r"timeout|timed out|refused|reset|exhausted|unable to acquire|not available|too many connections|deadlock|"
    r"out ?of ?memory|oom|heap|disk full|no space|unreachable|reserved for|max_client_conn|evict",
    re.IGNORECASE,
)
_CHANGES_PRODUCTION = re.compile(
    r"\b(restart|roll ?back|rollback|redeploy|scale|failover|terminate|kill|flush|raise|switch|enable|disable|pause)\b",
    re.IGNORECASE,
)
_STEP = re.compile(r"^\s*(?:[-*]|\d+\.)\s+(.*\S)\s*$")
# Only runbook sections that describe what to do (not symptoms, causes or timelines) become recommendations.
_ACTION_SECTION = re.compile(r"diagnos|mitigat|first action|approach|verification|checklist|action items|steps", re.IGNORECASE)


def _short(text: str, limit: int = 220) -> str:
    text = " ".join(text.split())
    return text if len(text) <= limit else text[: limit - 1] + "…"


def _simple(exception: str | None) -> str | None:
    return exception.rsplit(".", 1)[-1] if exception else None


class HeuristicProvider:
    name = "heuristic"
    model = "heuristic-rca-v2"
    degraded = True

    def analyze(self, request: AnalyzeRequest) -> ProviderResult:
        return ProviderResult(output=self.build(request), model=self.model)

    # ------------------------------------------------------------------------- reasoning

    def build(self, req: AnalyzeRequest) -> dict[str, Any]:
        inc = req.incident
        events = sorted(req.events, key=lambda e: e.timestamp)
        upstream = {edge.service: set(edge.dependsOn) for edge in req.serviceGraph}
        by_service: dict[str, list[EventIn]] = defaultdict(list)
        for e in events:
            by_service[e.service].append(e)

        origin = self._origin(inc.signals, by_service, upstream, events)
        origin_events = by_service.get(origin, []) if origin else []
        first = next((e for e in events if e.relation == "ROOT_CAUSE_CANDIDATE"), None) or (origin_events[0] if origin_events else None)

        services = sorted(set(inc.affectedServices) | set(by_service))
        errors = int(inc.signals.get("errorCount", len(events)) or 0)
        http5xx = int(inc.signals.get("http5xxCount", sum(1 for e in events if (e.httpStatus or 0) >= 500)) or 0)
        downstream = [s for s in services if s != origin]

        cause_text = "an unidentified failure"
        if first is not None:
            exc = _simple(first.exceptionType)
            cause_text = f"{exc + ': ' if exc else ''}{_short(first.message, 180)}"

        summary = (
            f"{len(services)} service(s) are failing ({', '.join(services)}), with {errors} correlated errors"
            f"{f' and {http5xx} HTTP 5xx responses' if http5xx else ''} since {inc.startedAt:%H:%M:%S} UTC. "
        )
        if origin:
            summary += f"Failures begin in {origin} ({cause_text})"
            summary += f"; {', '.join(downstream)} show downstream symptoms." if downstream else "."
        else:
            summary += "No single origin could be isolated from the evidence."

        reasons = []
        if origin and any(origin in upstream.get(s, set()) or self._is_upstream(origin, s, upstream) for s in downstream):
            reasons.append(f"{origin} is a dependency of the other affected services")
        if origin and events and by_service.get(origin) and by_service[origin][0] is events[0]:
            reasons.append("it is the first service to log errors")
        if first is not None and _CAUSAL.search(f"{first.message} {first.exceptionType or ''}"):
            reasons.append("its errors describe a resource or connectivity failure rather than a symptom")
        root_cause = (
            f"{origin}: {cause_text}." + (f" Reasoning: {'; '.join(reasons)}." if reasons else "")
            if origin else (inc.detectionHypothesis or "Insufficient evidence to determine a root cause.")
        )

        confidence = 0.45 + 0.08 * len(reasons) + (0.05 if req.knowledge else 0.0)
        evidence = self._evidence(events, origin, by_service)
        recommendations, used_sources = self._recommendations(req.knowledge, origin, first)
        sources, seen_docs = [], set()
        for k in req.knowledge:
            if (k.sourceId in used_sources or not used_sources) and k.documentId not in seen_docs:
                seen_docs.add(k.documentId)
                sources.append({"sourceId": k.sourceId,
                                "reason": f"Retrieved runbook/postmortem relevant to {origin or 'the failing services'}: {k.title}"})
        sources = sources[:4]

        alternatives = []
        if origin and downstream:
            alternatives.append(
                f"{origin} may itself be reacting to an uninstrumented shared dependency (network, DNS, node pressure).")
        alternatives.append(f"A recent deployment or configuration change to {origin or services[0] if services else 'a service'} "
                            "may have introduced the failure; compare the onset with the change log.")
        if http5xx and errors and http5xx / max(errors, 1) > 0.8:
            alternatives.append("A traffic spike or retry storm could be overloading the platform rather than a defect.")

        return {
            "summary": summary,
            "severity": inc.severity,
            "probableRootCause": root_cause,
            "confidence": round(min(confidence, 0.75), 2),
            "affectedServices": services,
            "evidence": evidence,
            "alternativeHypotheses": alternatives,
            "recommendations": recommendations,
            "sources": sources,
        }

    @staticmethod
    def _is_upstream(candidate: str, service: str, upstream: dict[str, set[str]], depth: int = 5) -> bool:
        frontier, seen = {service}, set()
        for _ in range(depth):
            nxt = set()
            for s in frontier:
                for dep in upstream.get(s, set()):
                    if dep == candidate:
                        return True
                    if dep not in seen:
                        seen.add(dep)
                        nxt.add(dep)
            frontier = nxt
        return False

    def _origin(self, signals: dict[str, Any], by_service: dict[str, list[EventIn]], upstream: dict[str, set[str]],
                events: list[EventIn]) -> str | None:
        suspected = signals.get("suspectedOrigin")
        if isinstance(suspected, dict) and suspected.get("service") in by_service:
            return suspected["service"]
        if not by_service:
            return None
        scores: Counter[str] = Counter()
        order = [s for s, _ in sorted(((s, evs[0].timestamp) for s, evs in by_service.items()), key=lambda x: x[1])]
        for rank, service in enumerate(order):
            scores[service] += (len(order) - rank)
            scores[service] += 3 * sum(1 for other in by_service if other != service and self._is_upstream(service, other, upstream))
            if any(_CAUSAL.search(f"{e.message} {e.exceptionType or ''}") for e in by_service[service]):
                scores[service] += 2
        return scores.most_common(1)[0][0]

    @staticmethod
    def _evidence(events: list[EventIn], origin: str | None, by_service: dict[str, list[EventIn]]) -> list[dict[str, str]]:
        chosen: list[dict[str, str]] = []
        seen: set[str] = set()

        def add(e: EventIn, reason: str) -> None:
            if e.eventId not in seen and len(chosen) < 7:
                seen.add(e.eventId)
                chosen.append({"eventId": e.eventId, "reason": reason})

        roots = [e for e in events if e.relation == "ROOT_CAUSE_CANDIDATE"]
        for i, e in enumerate(roots):
            add(e, f"Earliest failure in {e.service}, the suspected origin." if i == 0
                else f"Continued failure in {e.service} as the problem develops.")
        if origin and by_service.get(origin):
            add(by_service[origin][0], f"First error logged by {origin}.")
        for service, evs in by_service.items():
            if service == origin:
                continue
            e = evs[0]
            status = f" (HTTP {e.httpStatus})" if e.httpStatus else ""
            add(e, f"First failure in {service}{status}, consistent with a downstream symptom.")
        traced = [e for e in events if e.relation == "SAME_TRACE"]
        if traced:
            add(traced[0], "Shares a trace with failing requests, linking the services in a single request path.")
        return chosen

    @staticmethod
    def _recommendations(knowledge: list[KnowledgeIn], origin: str | None, first: EventIn | None) -> tuple[list[dict[str, Any]], set[str]]:
        recs: list[dict[str, Any]] = []
        used: set[str] = set()
        def heading(k: KnowledgeIn) -> str:
            return k.content.splitlines()[0] if k.content else ""

        actionable = [k for k in knowledge if _ACTION_SECTION.search(heading(k))]
        actionable.sort(key=lambda k: (0 if "mitigat" in heading(k).lower() else 1, -k.score))
        for chunk in actionable[:4]:
            for line in chunk.content.splitlines():
                m = _STEP.match(line)
                if not m:
                    continue
                step = m.group(1).strip()
                if len(step) < 25 or any(r["action"] == step for r in recs):
                    continue
                risky = bool(_CHANGES_PRODUCTION.search(step)) or "approval" in step.lower()
                recs.append({
                    "action": _short(step, 300),
                    "rationale": f"From '{chunk.title}'.",
                    "risk": "MEDIUM" if risky else "LOW",
                    "requiresApproval": risky,
                    "sourceIds": [chunk.sourceId],
                })
                used.add(chunk.sourceId)
                if len(recs) >= 5:
                    break
            if len(recs) >= 5:
                break
        if not recs:
            target = origin or "the failing service"
            recs.append({
                "action": f"Inspect the health and resource usage of {target} and its direct dependencies "
                          "for the window before the first error",
                "rationale": "The earliest failure is the best place to start a root-cause investigation.",
                "risk": "LOW", "requiresApproval": False, "sourceIds": [],
            })
        recs.append({
            "action": "Review deployments and configuration changes in the hour before the incident started",
            "rationale": "Most incidents correlate with a recent change.",
            "risk": "LOW", "requiresApproval": False, "sourceIds": [],
        })
        return recs[:6], used
