#!/usr/bin/env python3
"""Check final APK ABIs, ELF LOAD segment alignment and uncompressed ZIP native alignment."""
import argparse,json,struct,zipfile
p=argparse.ArgumentParser();p.add_argument('apk');a=p.parse_args()
report=[]
with zipfile.ZipFile(a.apk) as z:
 for info in z.infolist():
  if not info.filename.endswith('.so'):continue
  b=z.read(info);bits=b[4];end='<' if b[5]==1 else '>'
  if bits==2:
   phoff=struct.unpack_from(end+'Q',b,32)[0];entry,num=struct.unpack_from(end+'HH',b,54)
   aligns=[struct.unpack_from(end+'Q',b,phoff+i*entry+48)[0] for i in range(num) if struct.unpack_from(end+'I',b,phoff+i*entry)[0]==1]
  else:
   phoff=struct.unpack_from(end+'I',b,28)[0];entry,num=struct.unpack_from(end+'HH',b,42)
   aligns=[struct.unpack_from(end+'I',b,phoff+i*entry+28)[0] for i in range(num) if struct.unpack_from(end+'I',b,phoff+i*entry)[0]==1]
  # ZIP extra fields differ between central and local headers.
  with open(a.apk,'rb') as f:
   f.seek(info.header_offset+26);name_len,extra_len=struct.unpack('<HH',f.read(4))
  offset=info.header_offset+30+name_len+extra_len
  report.append(dict(library=info.filename,elf16k=all(v>=16384 for v in aligns),minLoadAlignment=min(aligns),zip16k=info.compress_type!=0 or offset%16384==0))
print(json.dumps(report,indent=2))
if not report or any(not r['elf16k'] or not r['zip16k'] for r in report):raise SystemExit(1)
