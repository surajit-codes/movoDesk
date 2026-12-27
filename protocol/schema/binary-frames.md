# MovoDesk v1 Binary Fast Path Layout

All multi-byte integers are **little-endian**. All opcodes (`0x01`, `0x02`, `0x03`) share a single `uint16` sequence counter per authenticated session per channel.

| Opcode | Name | Exact Bytes | Layout |
| --- | --- | --- | --- |
| `0x01` | `POINTER_DELTA` | 9 | `opcode:u8`, `seq:u16`, `dx:i16`, `dy:i16`, `flags:u8` (bits 2-7 = 0), `reserved:u8` (= 0) |
| `0x02` | `SCROLL_DELTA` | 8 | `opcode:u8`, `seq:u16`, `scrollX:i16`, `scrollY:i16`, `flags:u8` (= 0) |
| `0x03` | `BUTTON_EVENT` | 5 | `opcode:u8`, `seq:u16`, `button:u8` (1..3), `action:u8` (0..2) |
