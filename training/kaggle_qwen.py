# Train Fily on Qwen3-0.6B and Qwen3-1.7B together on Kaggle.
# Settings: Accelerator "GPU T4 x2", Internet on. Input: a PRIVATE dataset with train.jsonl and validation.jsonl.
# Paste each "# %%" cell. To keep it running with the browser closed, use Save Version -> Save & Run All.

# %% 1. Code, libraries and data
import glob, json, os, shutil, subprocess, sys
BRANCH = "qwen-training-base"          # change to "dev-deploy" once the pull request is merged
os.chdir("/kaggle/working")
if not os.path.exists("/kaggle/temp/X-Files"):
    subprocess.run(["git", "clone", "--depth", "1", "--branch", BRANCH,
                    "https://github.com/kishore-bot/X-Files.git", "/kaggle/temp/X-Files"], check=True)
os.chdir("/kaggle/temp/X-Files/training")
subprocess.run("pip install -q transformers==5.23.0 peft==0.21.3 accelerate==1.15.0 jsonschema sentencepiece", shell=True, check=True)
subprocess.run("pip uninstall -y -q torchao", shell=True, check=True)
os.makedirs("data/qwen", exist_ok=True)
for name in ("train.jsonl", "validation.jsonl"):
    found = glob.glob(f"/kaggle/input/**/{name}", recursive=True)
    assert len(found) == 1, f"Expected one {name} in the attached dataset, found {found}"
    shutil.copy(found[0], f"data/qwen/{name}")

# %% 2. Both base models, with the app's chat format
SIZES = ["0.6B", "1.7B"]
for size in SIZES:
    subprocess.run([sys.executable, "prepare_qwen.py", size, f"/kaggle/temp/base-{size}"], check=True)

# %% 3. Short trial on the longest rows: proves training works and measures its speed
def command(size, output, *extra):
    return [sys.executable, "train.py", "--model", f"/kaggle/temp/base-{size}", "--output", output, "--rank", "16",
            "--max-length", "2560", "--train-file", "data/qwen/train.jsonl",
            "--validation-file", "data/qwen/validation.jsonl", *extra]

def run_both(commands):
    """One model per GPU. Raises with the end of the log if either fails."""
    running = {}
    for gpu, (size, cmd) in enumerate(commands.items()):
        log = open(f"/kaggle/working/train-{size}.log", "w")
        running[size] = subprocess.Popen(cmd, env={**os.environ, "CUDA_VISIBLE_DEVICES": str(gpu)},
                                         stdout=log, stderr=subprocess.STDOUT)
    codes = {size: p.wait() for size, p in running.items()}
    for size, code in codes.items():
        tail = open(f"/kaggle/working/train-{size}.log").read()[-1500:]
        print(f"== {size}: exit {code}\n{tail}")
    return codes

codes = run_both({s: command(s, f"runs/trial-{s}", "--smoke", "--steps", "20") for s in SIZES})
assert not any(codes.values()), "The trial failed; read the log above before training."

# %% 4. Real training: one full pass, or as much as fits in HOURS
HOURS = 9.0                            # Kaggle ends a session at 12 hours
plan = {}
for s in SIZES:
    trial = json.load(open(f"runs/trial-{s}/report.json"))
    seconds = trial["log"][-1]["seconds"] / trial["steps"]
    full = (trial["training_examples"] + 3) // 4
    steps = min(full, int(HOURS * 3600 / seconds))
    plan[s] = command(s, f"runs/fily-qwen-{s}", "--steps", str(steps))
    print(f"{s}: {steps} of {full} steps, at most {steps * seconds / 3600:.1f} h")
codes = run_both(plan)

# %% 5. Save whichever finished; download the zips from the Output panel
for s in SIZES:
    if codes[s] == 0:
        shutil.make_archive(f"/kaggle/working/fily-qwen-{s}", "zip", f"runs/fily-qwen-{s}")
        report = json.load(open(f"runs/fily-qwen-{s}/report.json"))
        print(s, "validation loss", report["baseline_validation_loss"], "->", report["final_validation_loss"])
assert not any(codes.values()), "A model failed; its log is in the Output panel."
