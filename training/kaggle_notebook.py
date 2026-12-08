# Fily distillation on Kaggle. Paste each "# %%" cell into a Kaggle notebook (GPU T4, Internet on).
# Secrets: add GEMINI_API_KEY under Add-ons -> Secrets if you generate the data here.
# Inputs: your current Fily adapter uploaded as a Kaggle Dataset (edit ADAPTER below).

# %% 1. Get the training code and the libraries train.py pins
import os, subprocess, shutil
os.chdir("/kaggle/working")
if not os.path.exists("X-Files"):
    subprocess.run(["git", "clone", "--depth", "1", "--branch", "dev-deploy",
                    "https://github.com/kishore-bot/X-Files.git"], check=True)
os.chdir("/kaggle/working/X-Files/training")
subprocess.run("pip install -q transformers==5.23.0 peft==0.21.3 accelerate==1.15.0 jsonschema sentencepiece", shell=True, check=True)
# Kaggle ships torchao 0.10, which this peft refuses to load. LoRA training doesn't use it.
subprocess.run("pip uninstall -y -q torchao", shell=True, check=True)

# %% 2. Base model (LFM2.5-350M, the one the shipped Fily was trained on), downloaded once
from huggingface_hub import snapshot_download
BASE = "/kaggle/working/LFM2"
snapshot_download("LiquidAI/LFM2.5-350M", local_dir=BASE)

# %% 3. Data: generate with Gemini here (about 90 min at 10 requests/min), or upload data/distill from your PC
from kaggle_secrets import UserSecretsClient
os.environ["GEMINI_API_KEY"] = UserSecretsClient().get_secret("GEMINI_API_KEY")
subprocess.run("python distill_gemini.py all --count 300 --rpm 10", shell=True, check=True)
# Already generated on your PC? Upload training/data/distill as a dataset and instead run:
# shutil.copytree("/kaggle/input/fily-distill-data", "data/distill", dirs_exist_ok=True)

# %% 4. Your current adapter, so Fily keeps everything it already knows.
# No adapter? Set ADAPTER = None. Training then starts fresh from the base model, so build the data
# with a large replay first (distill_gemini.py build --replay 15000) so Fily relearns its app skills.
ADAPTER = "/kaggle/input/fily-adapter"          # edit: the dataset holding adapter_model.safetensors, or None
if ADAPTER:
    shutil.copytree(ADAPTER, "runs/fily-current", dirs_exist_ok=True)

# %% 5. Train (train.py uses float16 on a T4 automatically)
start = "--init-adapter runs/fily-current --learning-rate 5e-5" if ADAPTER else "--learning-rate 1e-4"
subprocess.run(
    f"python train.py --model {BASE} {start} --output runs/fily-distill-v1 "
    "--train-file data/distill/train.jsonl --validation-file data/distill/validation.jsonl",
    shell=True, check=True,
)

# %% 6. Download the new adapter (Output panel -> fily-distill-v1.zip), then export to GGUF on your PC
shutil.make_archive("/kaggle/working/fily-distill-v1", "zip", "runs/fily-distill-v1")
print("Done: download /kaggle/working/fily-distill-v1.zip")
