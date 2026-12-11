"""Reproduce the .705 LED policy driver using the owner's stock module."""
import argparse
import hashlib
from pathlib import Path
import struct

ORIGINAL = "c628a9a42ee82c13678daa96c551eab2d1ea685d18c270aa4bf8701fd4f16f82"
PATCHED = "6dfb13b8852c22fae417f1545f91325d07b28f715c1660910d18b578cd16e581"
CALLS = {
    "oplus_wired_current_set": 0x1AB4FC,
    "oplus_pps_switch_check_work": 0x16DC44,
    "oplus_pps_monitor_work": 0x17061C,
    "oplus_pps_subscribe_comm_topic": 0x1769E0,
    "oplus_pps_comm_subs_callback": 0x177AF0,
}

def prepare(data):
    if hashlib.sha256(data).hexdigest() != ORIGINAL:
        raise ValueError("Unexpected OEM PLR110 .705 driver digest")
    result = bytearray(data)
    for offset in CALLS.values():
        struct.pack_into("<I", result, offset, 0x14000002)
    build_id = bytes.fromhex("523cea8b43f39a2f79c4dcab29732ce049062d23")
    result[0x3C7988:0x3C7988 + len(build_id)] = build_id
    if hashlib.sha256(result).hexdigest() != PATCHED:
        raise ValueError("Unexpected patched driver digest")
    return result

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    image = prepare(args.original.read_bytes())
    with args.output.open("xb") as out:
        out.write(image)
    print(PATCHED)
