#!/usr/bin/env python3
"""C2LOG v1/v2 parser/exporter for C2 Monitor recordings (.c2log).

Usage:
  python3 parse_c2log.py record.c2log                 # summary
  python3 parse_c2log.py record.c2log.zip             # also .tar.gz
  python3 parse_c2log.py record.c2log out.csv         # also export CSV
"""
import csv
import struct
import sys

REC_V1 = 152
REC_V2 = 208


def u24(b, o):
    return b[o] | (b[o + 1] << 8) | (b[o + 2] << 16)


def u16(b, o):
    return b[o] | (b[o + 1] << 8)


def load_bytes(path):
    """Read raw C2LOG bytes, auto-unwrapping .zip / .tar.gz exports."""
    low = path.lower()
    if low.endswith(".zip"):
        import zipfile
        with zipfile.ZipFile(path) as z:
            names = [n for n in z.namelist() if not n.endswith("/")]
            return z.read(names[0])
    if low.endswith(".tar.gz") or low.endswith(".tgz"):
        import tarfile
        with tarfile.open(path, "r:gz") as t:
            for m in t.getmembers():
                if m.isfile():
                    return t.extractfile(m).read()
        raise SystemExit("tar.gz 里没有文件")
    with open(path, "rb") as f:
        return f.read()


def main():
    if len(sys.argv) < 2:
        print(__doc__)
        return 1
    path = sys.argv[1]
    if path.lower().endswith(".csv"):
        raise SystemExit("这是 CSV 文本，直接用文本编辑器/Excel 打开即可")
    data = load_bytes(path)
    if len(data) < 20 or data[:8] != b"C2LOG001":
        raise SystemExit("not a C2LOG file")
    version, created = struct.unpack(">iq", data[8:20])
    rec = REC_V2 if version >= 2 else REC_V1
    body = data[20:]
    n = len(body) // rec
    print(f"file={path} version={version} records={n} bytes={len(data)}")
    if n == 0:
        return 0
    rows = []
    ah = wh = 0.0
    tss = [struct.unpack(">q", body[i * rec:i * rec + 8])[0] for i in range(n)]
    t0 = t1 = None
    vmin = imin = pmin = 1e30
    vmax = imax = pmax = -1e30
    for idx in range(n):
        r = body[idx * rec:(idx + 1) * rec]
        ts, rate, direction, temp, sample_ms = struct.unpack(">qBBBB", r[:12])
        o = 12
        vs = [u24(r, o + 3 * k) / 1e5 for k in range(10)]; o += 30
        cs = [u24(r, o + 3 * k) / 1e5 for k in range(10)]; o += 30
        dp = [u16(r, o + 2 * k) / 1000 for k in range(10)]; o += 20
        dm = [u16(r, o + 2 * k) / 1000 for k in range(10)]; o += 20
        c1 = [u16(r, o + 2 * k) / 1000 for k in range(10)]; o += 20
        c2 = [u16(r, o + 2 * k) / 1000 for k in range(10)]; o += 20
        proto = maxpow = src = pos = pps = pps_cur = ""
        if version >= 2:
            rawp = r[152:208]
            def asc(a, b):
                return rawp[a - 152:b - 152].split(b"\0")[0].decode("ascii", "replace").strip()
            proto, maxpow, src, pos, pps, pps_cur = asc(152, 162), asc(162, 170), asc(170, 178), asc(178, 186), asc(186, 196), asc(196, 208)
        detail = " ".join(x for x in (maxpow, src, pos, pps, pps_cur) if x)
        # 用相邻帧时间戳算真实帧时长（USB 约 50ms/帧、BLE 200ms/帧），不再固定 20ms/点。
        if idx + 1 < n:
            frame_dt = (tss[idx + 1] - ts) / 1000.0
        elif idx > 0:
            frame_dt = (ts - tss[idx - 1]) / 1000.0
        else:
            frame_dt = (sample_ms if sample_ms > 0 else 5) * 10 / 1000.0
        if frame_dt <= 0 or frame_dt > 5.0:
            frame_dt = (sample_ms if sample_ms > 0 else 5) * 10 / 1000.0
        mean_i = sum(cs) / 10.0
        mean_p = sum(v * c for v, c in zip(vs, cs)) / 10.0
        ah += abs(mean_i) * frame_dt / 3600.0
        wh += abs(mean_p) * frame_dt / 3600.0
        if t0 is None:
            t0 = ts
        t1 = ts
        for k in range(10):
            v, c = vs[k], cs[k]
            p = v * c
            vmin, vmax = min(vmin, v), max(vmax, v)
            imin, imax = min(imin, c), max(imax, c)
            pmin, pmax = min(pmin, p), max(pmax, p)
        if len(sys.argv) > 2:
            # one row per frame: timestamp + latest sample (same as UI) + all 10 raw samples
            rows.append([ts, direction, temp, rate, proto, detail,
                         f"{vs[9]:.5f}", f"{cs[9]:.5f}", f"{vs[9]*cs[9]:.5f}",
                         f"{dp[9]:.3f}", f"{dm[9]:.3f}", f"{c1[9]:.3f}", f"{c2[9]:.3f}",
                         " ".join(f"{x:.5f}" for x in vs),
                         " ".join(f"{x:.5f}" for x in cs)])
    print(f"duration={((t1-t0)/1000 if t1 and t0 else 0):.2f}s  latest: V={vs[9]:.5f}V I={cs[9]:.5f}A P={vs[9]*cs[9]:.4f}W")
    print(f"V range {vmin:.5f}..{vmax:.5f}  I range {imin:.5f}..{imax:.5f}  P range {pmin:.4f}..{pmax:.4f}")
    print(f"integrated: {ah:.4f} Ah, {wh:.3f} Wh")
    if len(sys.argv) > 2:
        with open(sys.argv[2], "w", newline="", encoding="utf-8-sig") as f:
            w = csv.writer(f)
            w.writerow(["时间戳(ms)", "方向", "温度(℃)", "采样率档位", "协议", "协议详情", "电压(V)", "电流(A)", "功率(W)",
                        "D+(V)", "D-(V)", "CC1(V)", "CC2(V)", "电压样本0-9(V)", "电流样本0-9(A)"])
            w.writerows(rows)
        print("CSV ->", sys.argv[2])
    return 0


if __name__ == "__main__":
    raise SystemExit(main())