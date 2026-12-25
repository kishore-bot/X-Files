"""Fily on Qwen3: the recipe that made the shipped 700M model (fily-700-train), with only the base changed.

Kaggle script, GPU T4 x2, Internet on. Input: the private fily-700-data dataset (train/validation.jsonl,
train_gpu.py, train_tpu.py). Set SIZE to 0.6B or 1.7B and run one session for each.

Outputs in /kaggle/working:
  Fily-Qwen3-<SIZE>-Q8_0.gguf, Fily-Qwen3-<SIZE>-Q4_0.gguf   the model, two sizes
  adapter.zip                                                the LoRA adapter, report and progress log
"""
import glob
import os
import shutil
import subprocess
import sys
import tarfile
import urllib.request

SIZE = "0.6B"
W, T = "/kaggle/working", "/kaggle/temp"
os.makedirs(T, exist_ok=True)


def run(cmd):
    print("+", cmd, flush=True)
    subprocess.run(cmd, shell=True, check=True)


def fetch(url, path):
    print("download", url, flush=True)
    with urllib.request.urlopen(url, timeout=900) as r, open(path, "wb") as f:
        shutil.copyfileobj(r, f)


run("nvidia-smi; nproc; free -g; df -h /kaggle/working /kaggle/temp")
run(f"{sys.executable} -m pip uninstall -y -q torchao")
run(f"{sys.executable} -m pip install -q transformers==5.23.0 peft==0.21.3 accelerate==1.15.0 sentencepiece gguf huggingface_hub")

source = os.path.dirname(glob.glob("/kaggle/input/**/train.jsonl", recursive=True)[0])
data = f"{T}/data"
shutil.copytree(source, data, dirs_exist_ok=True)

from huggingface_hub import snapshot_download

base = snapshot_download(f"Qwen/Qwen3-{SIZE}", local_dir=f"{T}/base")
# FilyPrompt.render sends plain ChatML. Qwen's own template rewrites tool turns and inserts <think> blocks.
CHATML = ("{% for m in messages %}<|im_start|>{{ m['role'] }}\n{{ m['content'] }}<|im_end|>\n{% endfor %}"
          "{% if add_generation_prompt %}<|im_start|>assistant\n{% endif %}")
with open(f"{base}/chat_template.jinja", "w", newline="\n") as f:
    f.write(CHATML)

from transformers import AutoTokenizer

turns = [{"role": r, "content": r[0]} for r in ("system", "user", "assistant", "tool")]
expected = "".join(f"<|im_start|>{t['role']}\n{t['content']}<|im_end|>\n" for t in turns) + "<|im_start|>assistant\n"
rendered = AutoTokenizer.from_pretrained(base).apply_chat_template(turns, tokenize=False, add_generation_prompt=True)
assert rendered == expected, rendered

# The trainer names LFM2's layers, and its token limit was measured with LFM2's tokenizer.
trainer = open(f"{data}/train_gpu.py", encoding="utf-8").read()
for old, new in (("from train_tpu import TARGETS, examples",
                  "from train_tpu import examples\n\nTARGETS = ['q_proj', 'k_proj', 'v_proj', 'o_proj', 'gate_proj', 'up_proj', 'down_proj']"),
                 ("MAX_LENGTH = 1536", "MAX_LENGTH = 2560")):
    assert trainer.count(old) == 1, old
    trainer = trainer.replace(old, new)
with open(f"{data}/train_gpu.py", "w", encoding="utf-8") as f:
    f.write(trainer)

import torch

GPUS = torch.cuda.device_count()
assert GPUS >= 1, "no GPU attached"
# Half the micro-batch and twice the accumulation of the 700M run: the same tokens per step in less memory.
run(f"cd {data} && {sys.executable} -m torch.distributed.run --nproc_per_node {GPUS} train_gpu.py --model {base} --data {data} "
    f"--output {T}/run --epochs 2 --lr 2e-4 --rank 32 --tokens 2048 --accumulation {8 // GPUS}")

# Save the adapter before exporting, so a failed export doesn't lose the training.
for checkpoint in glob.glob(f"{T}/run/checkpoint-*"):
    shutil.rmtree(checkpoint)
shutil.copy(f"{data}/manifest.json", f"{T}/run/data-manifest.json")
shutil.make_archive(f"{W}/adapter", "zip", f"{T}/run")

# Merge on the CPU and export with llama.cpp b12377 (the build the app's worker uses).
from peft import PeftModel
from transformers import AutoModelForCausalLM

model = AutoModelForCausalLM.from_pretrained(base, dtype=torch.float32, attn_implementation="eager")
model = PeftModel.from_pretrained(model, f"{T}/run").merge_and_unload(safe_merge=True)
assert all(torch.isfinite(p).all().item() for p in model.parameters()), "non-finite merged weights"
model.to(torch.float16).save_pretrained(f"{T}/merged", safe_serialization=True)
AutoTokenizer.from_pretrained(base).save_pretrained(f"{T}/merged")
shutil.copy(f"{base}/chat_template.jinja", f"{T}/merged/chat_template.jinja")
del model

fetch("https://github.com/ggml-org/llama.cpp/releases/download/b12377/llama-b12377-bin-ubuntu-x64.tar.gz", f"{T}/bin.tgz")
fetch("https://github.com/ggml-org/llama.cpp/archive/refs/tags/b12377.tar.gz", f"{T}/src.tgz")
for name in ("bin.tgz", "src.tgz"):
    with tarfile.open(f"{T}/{name}") as t:
        t.extractall(f"{T}/llama", filter="data")
quantize = glob.glob(f"{T}/llama/**/llama-quantize", recursive=True)[0]
converter = glob.glob(f"{T}/llama/**/convert_hf_to_gguf.py", recursive=True)[0]
run(f"chmod +x {os.path.dirname(quantize)}/*")
os.environ["LD_LIBRARY_PATH"] = os.path.dirname(quantize) + ":" + os.environ.get("LD_LIBRARY_PATH", "")
run(f"{sys.executable} -m pip install -q {os.path.dirname(converter)}/gguf-py")
f16 = f"{T}/Fily-F16.gguf"
run(f"{sys.executable} {converter} {T}/merged --outtype f16 --outfile {f16} --model-name \"Fily Qwen3 {SIZE}\"")
for kind in ("Q8_0", "Q4_0"):
    run(f"{quantize} {f16} {W}/Fily-Qwen3-{SIZE}-{kind}.gguf {kind} 4")
print("Done", os.listdir(W), flush=True)
