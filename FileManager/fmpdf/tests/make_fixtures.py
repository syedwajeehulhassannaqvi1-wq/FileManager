#!/usr/bin/env python3
"""Makes the PDF files that the tests of fmpdf read (tests/data). Needs: reportlab, pypdf, qpdf.
The text of every file is written to <name>.expected (pages separated by a line =====PAGE=====).
Only needed to make the test files again; the files are in the zip."""
import os, subprocess, shutil
from reportlab.pdfgen import canvas
from reportlab.lib.pagesizes import A4
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont

D = os.path.join(os.path.dirname(os.path.abspath(__file__)), "data")
shutil.rmtree(D, ignore_errors=True)
os.makedirs(D)

def expected(name, pages):
    with open(os.path.join(D, name + ".expected"), "w", encoding="utf-8") as f:
        f.write("\n=====PAGE=====\n".join(" ".join(p) if isinstance(p, list) else p for p in pages))

def make(name, pages, font="Helvetica", size=12, compress=1, expect=None):
    c = canvas.Canvas(os.path.join(D, name + ".pdf"), pagesize=A4, pageCompression=compress)
    for lines in pages:
        c.setFont(font, size)
        y = 800
        for line in lines:
            c.drawString(60, y, line)
            y -= 18
        c.showPage()
    c.save()
    expected(name, expect if expect is not None else ["\n".join(p) for p in pages])

LOREM = ["The quick brown fox jumps over the lazy dog.",
         "Pack my box with five dozen liquor jugs 0123456789.",
         "How vexingly quick daft zebras jump! (parentheses) [brackets] {braces}",
         "Email: someone@example.com, price: $12.50 + 15% tax = $14.38"]
make("plain", [LOREM, ["Second page, first line.", "Second page, second line."], ["Third page only has one line."]])
make("plain_nocompress", [LOREM], compress=0)
make("times_accents", [["Caf\u00e9 cr\u00e8me \u2013 \u201cquotes\u201d \u2019apostrophe\u2019 \u2022 bullet",
                        "Na\u00efve Z\u00fcrich \u00dcber \u00e5ngstr\u00f6m \u00f1 \u00df \u20ac 100"]], font="Times-Roman")
make("courier", [["def main():", "    print('hello world')", "    return 0"]], font="Courier")

# TrueType font with Greek, Cyrillic and Arabic (Arabic drawn in screen order: right to left text is stored reversed)
pdfmetrics.registerFont(TTFont("DejaVu", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"))
greek = "\u0391\u03bb\u03c6\u03ac\u03b2\u03b7\u03c4\u03bf \u03b5\u03bb\u03bb\u03b7\u03bd\u03b9\u03ba\u03cc"
cyr = "\u041f\u0440\u0438\u0432\u0435\u0442 \u043c\u0438\u0440 \u0434\u043e\u0431\u0440\u044b\u0439 \u0434\u0435\u043d\u044c"
arabic = "\u0645\u0631\u062d\u0628\u0627 \u0628\u0627\u0644\u0639\u0627\u0644\u0645"   # logical order
urdu = "\u06a9\u06cc\u0627 \u062d\u0627\u0644 \u06a9\u062a\u0627\u0628"   # only letters that the font has
c = canvas.Canvas(os.path.join(D, "unicode_ttf.pdf"), pagesize=A4)
c.setFont("DejaVu", 14)
c.drawString(60, 800, "Latin text first")
c.drawString(60, 780, greek)
c.drawString(60, 760, cyr)
c.drawString(60, 740, arabic[::-1])
c.drawString(60, 720, urdu[::-1])
c.showPage(); c.save()
expected("unicode_ttf", ["Latin text first\n%s\n%s\n%s\n%s" % (greek, cyr, arabic, urdu)])

# a form XObject (text inside a form) and text drawn with other positions
c = canvas.Canvas(os.path.join(D, "form.pdf"), pagesize=A4)
c.beginForm("f1")
c.setFont("Helvetica", 12)
c.drawString(60, 700, "Text inside a form object.")
c.endForm()
c.setFont("Helvetica", 12)
c.drawString(60, 800, "Before the form.")
c.doForm("f1")
c.drawString(60, 650, "After the form.")
c.showPage(); c.save()
expected("form", ["Before the form.\nText inside a form object.\nAfter the form."])

# words with gaps (spaces come from the gap), one word per drawString
c = canvas.Canvas(os.path.join(D, "gaps.pdf"), pagesize=A4)
c.setFont("Helvetica", 12)
x = 60
for w in ["Spaces", "come", "from", "the", "gaps", "between", "words"]:
    c.drawString(x, 800, w)
    x += pdfmetrics.stringWidth(w, "Helvetica", 12) + 3.6
c.showPage(); c.save()
expected("gaps", ["Spaces come from the gaps between words"])

# only a drawing, no text
c = canvas.Canvas(os.path.join(D, "image_only.pdf"), pagesize=A4)
c.rect(100, 100, 200, 200, fill=1)
c.showPage(); c.save()
expected("image_only", [""])

make("many_pages", [["Page number %d of 120" % (i + 1), "Line two of page %d" % (i + 1)] for i in range(120)])

def qpdf(args, out, check_ok=(0, 3)):
    r = subprocess.run(["qpdf"] + args, capture_output=True, text=True)
    if r.returncode not in check_ok:
        raise SystemExit("qpdf failed: %s %s" % (args, r.stderr))

def copy_expected(src, dst):
    shutil.copy(os.path.join(D, src + ".expected"), os.path.join(D, dst + ".expected"))

src = os.path.join(D, "plain.pdf")
qpdf(["--object-streams=generate", "--stream-data=compress", src, os.path.join(D, "objstm.pdf")], None)
copy_expected("plain", "objstm")
qpdf(["--linearize", src, os.path.join(D, "linearized.pdf")], None)
copy_expected("plain", "linearized")
qpdf(["--qdf", "--object-streams=disable", src, os.path.join(D, "qdf.pdf")], None)
copy_expected("plain", "qdf")

# encryption (user password user123, owner password owner456)
for name, bits, extra in [("enc_rc4_40", "40", ["--allow-weak-crypto"]), ("enc_rc4_128", "128", ["--allow-weak-crypto", "--use-aes=n"]),
                          ("enc_aes128", "128", ["--use-aes=y"]), ("enc_aes256", "256", [])]:
    weak = [x for x in extra if x == "--allow-weak-crypto"]
    rest = [x for x in extra if x != "--allow-weak-crypto"]
    qpdf(weak + ["--encrypt", "user123", "owner456", bits] + rest + ["--", src, os.path.join(D, name + ".pdf")], None)
    copy_expected("plain", name)
qpdf(["--encrypt", "user123", "owner456", "256", "--", os.path.join(D, "objstm.pdf"), os.path.join(D, "enc_aes256_objstm.pdf")], None)
copy_expected("plain", "enc_aes256_objstm")
qpdf(["--encrypt", "user123", "owner456", "128", "--use-aes=y", "--", os.path.join(D, "objstm.pdf"), os.path.join(D, "enc_aes128_objstm.pdf")], None)
copy_expected("plain", "enc_aes128_objstm")
qpdf(["--encrypt", "", "owner456", "128", "--use-aes=y", "--print=none", "--", src, os.path.join(D, "enc_emptyuser.pdf")], None)
copy_expected("plain", "enc_emptyuser")
qpdf(["--encrypt", "user123", "owner456", "256", "--", os.path.join(D, "unicode_ttf.pdf"), os.path.join(D, "enc_unicode.pdf")], None)
copy_expected("unicode_ttf", "enc_unicode")

# R5 (the older AES-256) with pypdf
from pypdf import PdfReader, PdfWriter
w = PdfWriter(clone_from=PdfReader(src))
w.encrypt("user123", "owner456", algorithm="AES-256-R5")
with open(os.path.join(D, "enc_aes256_r5.pdf"), "wb") as f:
    w.write(f)
copy_expected("plain", "enc_aes256_r5")

# damaged files
data = open(src, "rb").read()
i = data.rfind(b"startxref")
open(os.path.join(D, "broken_startxref.pdf"), "wb").write(data[:i] + b"startxref\n99999999\n%%EOF\n")
copy_expected("plain", "broken_startxref")
open(os.path.join(D, "broken_truncated.pdf"), "wb").write(data[:len(data) - 400])
copy_expected("plain", "broken_truncated")
j = data.rfind(b"xref")
open(os.path.join(D, "broken_noxref.pdf"), "wb").write(data[:data.rfind(b"\nxref")] + b"\n")
copy_expected("plain", "broken_noxref")
od = open(os.path.join(D, "objstm.pdf"), "rb").read()
k = od.rfind(b"startxref")
open(os.path.join(D, "broken_objstm_startxref.pdf"), "wb").write(od[:k] + b"startxref\n12345\n%%EOF\n")
copy_expected("plain", "broken_objstm_startxref")
ed = open(os.path.join(D, "enc_aes128.pdf"), "rb").read()
e = ed.rfind(b"startxref")
open(os.path.join(D, "broken_enc_startxref.pdf"), "wb").write(ed[:e] + b"startxref\n777\n%%EOF\n")
copy_expected("plain", "broken_enc_startxref")
print(len(os.listdir(D)) // 2, "test files made")
