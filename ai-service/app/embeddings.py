"""Embedding providers behind a small interface (provider-agnostic, ADR-006).

The default ``hashing`` provider is a deterministic feature-hashing embedder: no network, no model download,
identical vectors across restarts. It captures lexical overlap (unigrams + bigrams, sub-linear TF), which works
well for runbooks whose vocabulary matches log messages. Swap in a neural provider by implementing
``EmbeddingProvider`` and selecting it with ``EMBEDDING_PROVIDER``.
"""

from __future__ import annotations

import hashlib
import math
import re
from typing import Protocol

_TOKEN = re.compile(r"[a-z0-9]+")
_STOP = {
    "the", "a", "an", "and", "or", "of", "to", "in", "on", "for", "is", "are", "was", "were", "be", "with",
    "at", "by", "from", "this", "that", "it", "as", "not", "no", "if", "then",
}


class EmbeddingProvider(Protocol):
    model: str
    dimensions: int

    def embed(self, texts: list[str]) -> list[list[float]]: ...


class HashingEmbedder:
    def __init__(self, dimensions: int = 384) -> None:
        self.dimensions = dimensions
        self.model = f"hashing-{dimensions}-v1"

    @staticmethod
    def _features(text: str) -> list[str]:
        words = [w for w in _TOKEN.findall(text.lower()) if len(w) > 1 and w not in _STOP]
        # Unigrams plus bigrams: bigrams add phrase signal ("connection_pool" vs. "pool" alone).
        return words + [f"{a}_{b}" for a, b in zip(words, words[1:], strict=False)]

    def _vector(self, text: str) -> list[float]:
        counts: dict[str, int] = {}
        for feature in self._features(text):
            counts[feature] = counts.get(feature, 0) + 1
        vec = [0.0] * self.dimensions
        for feature, count in counts.items():
            digest = hashlib.blake2b(feature.encode("utf-8"), digest_size=8).digest()
            index = int.from_bytes(digest[:4], "little") % self.dimensions
            sign = 1.0 if digest[4] & 1 else -1.0
            weight = (1.0 + math.log(count)) * (1.4 if "_" in feature else 1.0)
            vec[index] += sign * weight
        norm = math.sqrt(sum(v * v for v in vec))
        return [round(v / norm, 6) for v in vec] if norm else vec

    def embed(self, texts: list[str]) -> list[list[float]]:
        return [self._vector(t) for t in texts]


def build_embedder(provider: str, dimensions: int) -> EmbeddingProvider:
    if provider == "hashing":
        return HashingEmbedder(dimensions)
    raise ValueError(f"Unknown EMBEDDING_PROVIDER '{provider}'. Supported: hashing")
