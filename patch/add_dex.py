"""Append a dex to an APK as the next classesN.dex. Usage: python -I add_dex.py <apk> <dex>"""
import re
import sys
import zipfile

apk, dex = sys.argv[1:3]
names = zipfile.ZipFile(apk).namelist()
n = len([x for x in names if re.fullmatch(r"classes\d*\.dex", x)])
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, f"classes{n + 1}.dex")
print(f"hook -> classes{n + 1}.dex")
