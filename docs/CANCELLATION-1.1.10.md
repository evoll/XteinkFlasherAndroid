# 1.1.10 — cancellation safety

Cancel is accepted during source read/preparation, ROM sync and read-only capture, but is deliberately disabled once a destructive flash transaction starts. Reset the cancellation flag synchronously when claiming a new UI operation, not after reading the source file. Check for cancellation between sync attempts. The cancellation gate atomically checks for cancellation before marking the first erase as irreversible. No application-level cancel/rollback after erase begins; a physical USB loss is still not recoverable automatically. This is a conservative safety decision for full flash and restoration.

Tests exercise cancellation before erase, cancellation rejection after erase begins, and reset for subsequent operations. Real disconnect/interruption tests still require a reader with a recovery path.

Final validation refinement: reject images with no segment payload and normal restoration of a dump where both OTA slots are erased; diagnostic capture is still permitted. This checks structure, not actual boot or model-specific firmware behavior.
