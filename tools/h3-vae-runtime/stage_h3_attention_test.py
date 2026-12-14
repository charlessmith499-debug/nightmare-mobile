"""Apply only the exact experimental H3 model edits from the shipping stage."""
import ast
from pathlib import Path
import sys

source = Path(__file__).resolve().parents[1] / "h3_phone_stream_frames.py"
model = Path(sys.argv[1]) / "src/model/diffusion/minimax_h3.hpp"
content = model.read_text()
count = 0
for node in ast.parse(source.read_text()).body:
    if not isinstance(node, ast.Expr) or not isinstance(node.value, ast.Call):
        continue
    call = node.value
    if not isinstance(call.func, ast.Name) or call.func.id != "edit":
        continue
    if len(call.args) != 3 or not isinstance(call.args[0], ast.Name) or call.args[0].id != "h3_model":
        continue
    old, new = map(ast.literal_eval, call.args[1:])
    if content.count(old) != 1:
        raise RuntimeError("H3 attention cut patch anchor mismatch")
    content = content.replace(old, new)
    count += 1
if count != 4:
    raise RuntimeError(f"Expected four exact H3 edits, got {count}")
model.write_text(content)
