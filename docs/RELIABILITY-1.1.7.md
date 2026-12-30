# 1.1.7 — USB stream and Android file reliability

- Persistent bounded SLIP framer retains split and coalesced frames without discarding the remainder of a USB read.
- Reject invalid SLIP escapes, skip malformed packets and unrelated command echoes within a monotonic timeout. Do not retry destructive flash writes.
- Clear queued and transport input around sync and baud changes.
- SAF metadata queries handle missing/null names and sizes and provider exceptions. Actual content is bounded by the correct selected partition size; unknown advertised sizes no longer block a valid firmware selection.
- Unit tests cover fragmented and combined frames, escapes, oversized frame recovery and clearing input.
- Real USB cable/device disconnect, permission prompt, USB drive transitions and Android document-provider compatibility still need hardware tests. No change to model geometry or VID/PID.
