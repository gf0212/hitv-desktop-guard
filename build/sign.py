import base64, hashlib, zipfile, io, datetime, os
from cryptography import x509
from cryptography.x509.oid import NameOID
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.hazmat.primitives.serialization import pkcs7

import sys
SRC = sys.argv[1] if len(sys.argv)>1 else "app-unsigned.apk"
OUT = sys.argv[2] if len(sys.argv)>2 else "hitv-desktop-guard-signed.apk"

def b64(b): return base64.b64encode(b).decode()

def wrap(line, width=70):
    out, buf = [], line
    while len(buf.encode()) > width:
        cut = width
        while len(buf[:cut].encode()) > width: cut -= 1
        out.append(buf[:cut]); buf = " " + buf[cut:]
    out.append(buf)
    return "\r\n".join(out)

# 1) 收集条目摘要
entries = {}
with zipfile.ZipFile(SRC) as z:
    order = z.namelist()
    for n in order:
        entries[n] = hashlib.sha1(z.read(n)).digest()

# 2) MANIFEST.MF
main_attr = "Manifest-Version: 1.0\r\nCreated-By: hitv-desktop-guard\r\n\r\n"
sections = []
for n in order:
    sections.append(wrap("Name: " + n) + "\r\n" + wrap("SHA1-Digest: " + b64(entries[n])) + "\r\n\r\n")
manifest = main_attr + "".join(sections)

# 3) CERT.SF
main_sec = main_attr.replace("\r\n", "\n").strip()
sf = "Signature-Version: 1.0\r\nCreated-By: hitv-desktop-guard\r\n"
sf += wrap("SHA1-Digest-Manifest: " + b64(hashlib.sha1(manifest.encode()).digest())) + "\r\n"
sf += wrap("SHA1-Digest-Manifest-Main-Attributes: " + b64(hashlib.sha1(main_attr.encode()).digest())) + "\r\n\r\n"
for n in order:
    sec = wrap("Name: " + n) + "\r\n" + wrap("SHA1-Digest: " + b64(entries[n])) + "\r\n\r\n"
    sf += wrap("Name: " + n) + "\r\n" + wrap("SHA1-Digest: " + b64(hashlib.sha1(sec.encode()).digest())) + "\r\n\r\n"

# 4) 自签证书（固定密钥，保证后续版本可覆盖安装）
#    首次运行会在当前目录生成 keys/，之后必须一直复用同一对，
#    换密钥会导致覆盖安装报 INSTALL_FAILED_UPDATE_INCOMPATIBLE。
import os as _os
_os.makedirs("keys", exist_ok=True)
KEYF, CRTF = "keys/apk_key.pem", "keys/apk_cert.pem"
if os.path.exists(KEYF) and os.path.exists(CRTF):
    key = serialization.load_pem_private_key(open(KEYF, "rb").read(), password=None)
    cert = x509.load_pem_x509_certificate(open(CRTF, "rb").read())
else:
    key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "hitv-desktop-guard"),
                      x509.NameAttribute(NameOID.ORGANIZATION_NAME, "hitv-desktop-guard"),
                      x509.NameAttribute(NameOID.COUNTRY_NAME, "CN")])
    now = datetime.datetime.now(datetime.timezone.utc).replace(tzinfo=None)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(now - datetime.timedelta(days=1))
            .not_valid_after(now + datetime.timedelta(days=3650))
            .sign(key, hashes.SHA256()))
    open(KEYF, "wb").write(key.private_bytes(serialization.Encoding.PEM,
        serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
    open(CRTF, "wb").write(cert.public_bytes(serialization.Encoding.PEM))

# 5) PKCS#7 (CERT.RSA)
sig = (pkcs7.PKCS7SignatureBuilder().set_data(sf.encode())
       .add_signer(cert, key, hashes.SHA256())
       .sign(serialization.Encoding.DER, [pkcs7.PKCS7Options.Binary]))

# 6) 打包
with zipfile.ZipFile(OUT, "w", zipfile.ZIP_DEFLATED) as zo:
    for n in order:
        zo.writestr(zipfile.ZipInfo(n, date_time=(2026,1,1,0,0,0)), zipfile.ZipFile(SRC).read(n))
    zo.writestr("META-INF/MANIFEST.MF", manifest)
    zo.writestr("META-INF/CERT.SF", sf)
    zo.writestr("META-INF/CERT.RSA", sig)
print("signed ->", OUT)
