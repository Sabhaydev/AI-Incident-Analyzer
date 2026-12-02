# Runbook: JVM memory pressure and OutOfMemoryError

## Symptoms

- Increasing GC pause times (`G1 Evacuation Pause` above 500ms) and heap usage above 90% after collection.
- `java.lang.OutOfMemoryError: Java heap space` or `GC overhead limit exceeded`.
- The pod restarts (OOMKilled) and callers see `Connection refused` or 503 responses.

## Diagnosis

1. Capture evidence before restarting: heap dump (`jcmd <pid> GC.heap_dump /tmp/heap.hprof`) and GC logs.
2. Check whether heap growth correlates with a deployment (memory leak) or with traffic (undersized heap).
3. Look for unbounded caches, large result sets loaded into memory, or retained request payloads.

## Mitigation

- Short term: restart the affected pods one at a time to restore capacity (production change, requires approval).
- If a recent release introduced the leak, roll back (requires approval).
- Raise the memory limit only if the leak is ruled out.

## inventory-service notes

inventory-service caches reservation snapshots in memory. Version 3.8 introduced a size-bounded cache (`inventory.cache.max-entries`); a missing bound is the most common cause of OOM in this service.
