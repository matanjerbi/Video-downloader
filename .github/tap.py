"""Taps the element whose text or description matches argv[1] (argv[2] = which match)."""
import re, subprocess, sys, time
want, nth = sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 0
for _ in range(5):
    subprocess.run("adb shell uiautomator dump /sdcard/u.xml", shell=True, capture_output=True)
    x = subprocess.run("adb exec-out cat /sdcard/u.xml", shell=True, capture_output=True).stdout.decode("utf8", "ignore")
    hits = [n for n in re.findall(r"<node[^>]*>", x) if (f'text="{want[:-1]}' in n if want.endswith("*") else f'text="{want}"' in n or f'content-desc="{want}"' in n)]
    if len(hits) > nth:
        a, b, c, d = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', hits[nth]).groups())
        if len(sys.argv) > 3:  # drag between two fractions of the width
            p, q = (int(a + (c - a) * float(v)) for v in sys.argv[3:5])
            subprocess.run(f"adb shell input swipe {p} {(b+d)//2} {q} {(b+d)//2} 700", shell=True); time.sleep(2); sys.exit()
        subprocess.run(f"adb shell input tap {(a+c)//2} {(b+d)//2}", shell=True); time.sleep(2); sys.exit()
    time.sleep(2)
print("NOT FOUND", want); print(re.findall(r'(?:text|content-desc)="([^"]+)"', x)[:60]); sys.exit(1)
