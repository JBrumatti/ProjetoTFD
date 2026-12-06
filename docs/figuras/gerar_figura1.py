import sys

NAVY = "#14306b"
BLUE = "#1f4e8c"
BORDER = "#9cb6e6"
SHARD_FILL = "#e2f0fc"
FONT = "Helvetica, Arial, sans-serif"

out = []
a = out.append

W, H = 1780, 975
a(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {W} {H}" width="{W}" height="{H}" font-family="{FONT}">')
a(f'<rect width="{W}" height="{H}" fill="#ffffff"/>')


def box(x, y, w, h, fill="#ffffff", r=16):
    a(f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{r}" fill="{fill}" stroke="{BORDER}" stroke-width="2"/>')


def text(x, y, s, size=26, weight="normal", color=NAVY, anchor="middle"):
    a(f'<text x="{x}" y="{y}" font-size="{size}" font-weight="{weight}" fill="{color}" text-anchor="{anchor}">{s}</text>')


def head(x, y, d):
    L, Wd = 16, 8
    pts = {"r": [(x, y), (x - L, y - Wd), (x - L, y + Wd)],
           "l": [(x, y), (x + L, y - Wd), (x + L, y + Wd)],
           "d": [(x, y), (x - Wd, y - L), (x + Wd, y - L)],
           "u": [(x, y), (x - Wd, y + L), (x + Wd, y + L)]}[d]
    a('<polygon points="' + " ".join(f"{px},{py}" for px, py in pts) + f'" fill="{BLUE}"/>')


def line(d, heads, dashed=False):
    dash = ' stroke-dasharray="10 8"' if dashed else ""
    a(f'<path d="{d}" fill="none" stroke="{BLUE}" stroke-width="3"{dash}/>')
    for h in heads:
        head(*h)


def node(x, y, w, h, title, sub, badge=True):
    box(x, y, w, h)
    text(x + w / 2, y + 50, title, 36, "bold")
    text(x + w / 2, y + 92, sub, 27)
    if badge:
        a(f'<rect x="{x + w - 66}" y="{y + 12}" width="54" height="26" rx="7" fill="{BLUE}"/>')
        text(x + w - 39, y + 31, "API", 16, "bold", "#ffffff")


# ---------------- Linha de cima ----------------
# Cliente
box(30, 45, 330, 150)
text(195, 95, "Cliente", 36, "bold")
text(195, 133, "Simulador", 27)
text(195, 168, "Lista de endereços", 21)

# Camada de entrada (API em todas as réplicas)
EX, EY, EW, EH = 590, 30, 620, 185
box(EX, EY, EW, EH)
text(EX + EW / 2, EY + 50, "API REST · Active-Active", 36, "bold")
text(EX + EW / 2, EY + 88, "Encaminhamento por ID em todas as réplicas", 23)
chip_w, gap = 88, 12
cx0 = EX + (EW - (6 * chip_w + 5 * gap)) / 2
labels = ["S0 · R1", "S0 · R2", "S0 · R3", "S1 · R1", "S1 · R2", "S1 · R3"]
for i, lab in enumerate(labels):
    cx = cx0 + i * (chip_w + gap)
    a(f'<rect x="{cx}" y="{EY + 112}" width="{chip_w}" height="48" rx="9" fill="{SHARD_FILL}" stroke="{BORDER}" stroke-width="1.5"/>')
    text(cx + chip_w / 2, EY + 143, lab, 19, "bold")

# Cliente -> entrada
line(f"M360,120 L{EX - 14},120", [(EX, 120, "r")])
text((360 + EX) / 2, 106, "HTTP", 24, color=BLUE)
text((360 + EX) / 2, 152, "Se falhar, repete noutra", 16, color=BLUE)
text((360 + EX) / 2, 174, "com o mesmo requestId", 16, color=BLUE)

# ZooKeeper
box(1340, 45, 410, 150)
text(1545, 105, "ZooKeeper", 36, "bold")
text(1545, 148, "Liderança por shard", 27)
line(f"M{EX + EW},120 L1326,120", [(1340, 120, "r")], dashed=True)
text((EX + EW + 1340) / 2, 104, "Descoberta", 22, color=BLUE)

# ---------------- Shards ----------------
SY = 330


def shard(dx, title):
    box(32 + dx, SY, 833, 560, fill=SHARD_FILL, r=22)
    text(448 + dx, SY + 58, title, 38, "bold")
    node(193 + dx, SY + 125, 526, 118, "Primary", "Armazenamento local")
    node(65 + dx, SY + 370, 365, 118, "Backup 1", "Armazenamento local")
    node(467 + dx, SY + 370, 368, 118, "Backup 2", "Armazenamento local")
    for x, lab, anchor, lx in ((278, "Mensagens URB", "end", 262), (609, "Mensagens URB", "start", 625)):
        line(f"M{x + dx},{SY + 259} L{x + dx},{SY + 354}", [(x + dx, SY + 243, "u"), (x + dx, SY + 370, "d")])
        text(lx + dx, SY + 315, lab, 25, anchor=anchor)
    line(f"M{228 + dx},{SY + 504} L{228 + dx},{SY + 515} Q{228 + dx},{SY + 530} {243 + dx},{SY + 530} "
         f"L{657 + dx},{SY + 530} Q{672 + dx},{SY + 530} {672 + dx},{SY + 515} L{672 + dx},{SY + 504}", [(228 + dx, SY + 488, "u"), (672 + dx, SY + 488, "u")])
    text(450 + dx, SY + 520, "Mensagens URB", 25)


shard(0, "Shard 0 · IDs pares")
shard(876, "Shard 1 · IDs ímpares")

# Reencaminhamento para o primary de cada shard
PY = SY + 184  # meio do primary
line(f"M870,{EY + EH} L870,250 Q870,268 852,268 L93,268 Q75,268 75,286 L75,{PY - 18} Q75,{PY} 93,{PY} L179,{PY}", [(193, PY, "r")])
line(f"M930,{EY + EH} L930,250 Q930,268 948,268 L992,268 Q1010,268 1010,286 L1010,{PY - 18} Q1010,{PY} 1028,{PY} L1055,{PY}", [(1069, PY, "r")])
text(470, 256, "Reencaminha ao primary do shard", 22, color=BLUE)

# Nota
text(W / 2, 935, "Cada réplica expõe a API (etiqueta API): as seis instâncias da camada de entrada são os próprios "
     "processos das réplicas.", 21)
text(W / 2, 963, "Primary e backup são papéis que mudam com o failover; o encaminhamento não guarda estado.", 21)

a("</svg>")
open(sys.argv[1], "w", encoding="utf-8").write("\n".join(out))
