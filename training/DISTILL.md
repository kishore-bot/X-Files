# Training Fily with Gemini as the teacher

This guide was written for the earlier 350M Fily (LiquidAI LFM2.5-350M with a LoRA adapter). The app now
ships a fine-tune of LFM2-700M; see the [AI guide](../docs/AI.md). The app already answers dates, amounts,
contacts and key points itself (`FilyAnswers.kt`). What still reaches the model is the open
question about a file: *who is sending the budget*, *why was the order cancelled*, *is Lena coming*,
*explain the refund rule*. `distill_gemini.py` uses Gemini to write the training data for exactly
that step. Gemini writes realistic documents, plus spoken questions and ideal short answers. It then
checks its own answers. The script keeps only answers the app's retrieval and grounding would
support, and writes the rows in the format `train.py` reads.

```
Gemini (teacher)            this PC or Kaggle               your PC                    phone
documents -> Q&A -> check -> build rows -> LoRA training -> merge + GGUF export -> models-v2 release
```

## 1. Generate the data (any computer, no GPU)

Needs Python 3.10+ and your Gemini API key. The key is only read from the environment and is
never saved.

```powershell
cd training
$env:GEMINI_API_KEY = "your key"
python distill_gemini.py models                 # pick a model from this list if the default is missing
python distill_gemini.py all --count 300        # about 900 requests; ~90 min at the free 10/min
```

- Each stage resumes where it stopped, so rerun the same command after a quota error.
- If your key allows more requests per minute, add `--rpm 60`.
- To use a stronger teacher, add `--teacher <model id>` (pick the id from the `models` list).
- Output goes to `training/data/distill/`:
  - `documents.jsonl` and `qa.jsonl`: the teacher's raw output.
  - `train/validation/test.jsonl`: rows ready for `train.py`.
  - `manifest.json`: row counts and how many answers were dropped as unsupported.
- These files are gitignored. Read through a few rows of `qa.jsonl` before training.
- 300 documents give about 3,000 questions. 400 rows of the old training data are mixed in
  (`--replay`) so Fily keeps its commands and actions. Replay needs `data/train.jsonl`. Without
  it, train from your current adapter (step 2), which already knows them.

## 2a. Train on Kaggle (free GPU)

1. Create a Kaggle notebook and set **Accelerator** to **GPU T4 x2** (one is used). Turn
   **Internet** on.
2. Store the key as a secret: **Add-ons → Secrets → `GEMINI_API_KEY`**. This is only needed if you
   generate the data on Kaggle.
3. Upload your current adapter folder as a Kaggle Dataset (for example `fily-adapter`). It's the
   folder with `adapter_model.safetensors` that the shipped model was exported from.
4. Paste and run `kaggle_notebook.py` cell by cell (cells are marked `# %%`).

## 2b. Train on this PC (NVIDIA GPU, 4 GB or more)

```powershell
cd training
py -3.13 -m venv .venv; .venv\Scripts\activate
pip install torch --index-url https://download.pytorch.org/whl/cu124
pip install transformers==5.23.0 peft==0.21.3 accelerate==1.15.0 safetensors sentencepiece jsonschema huggingface_hub
python -c "from huggingface_hub import snapshot_download; snapshot_download('LiquidAI/LFM2.5-350M', local_dir=r'$HOME\Downloads\LFM2')"
python train.py --init-adapter runs/<your current adapter> --output runs/fily-distill-v1 `
  --train-file data/distill/train.jsonl --validation-file data/distill/validation.jsonl --learning-rate 5e-5
```

`train.py` refuses CPU training, refuses to overwrite an adapter, and stops rather than truncating
rows that are too long. If it stops because rows are too long, look in `runs/.../tokenization.json`.

## 3. Check it, export it, ship it

```powershell
python get_quant_tools.py                                  # llama.cpp tools, once
python export_quantized.py --adapter runs/fily-distill-v1 --output exports/fily-distill-v1
python eval_harness.py --model exports/fily-distill-v1/<file>.gguf --suite distill/test --output runs/eval-distill.json
python eval_harness.py --model exports/fily-distill-v1/<file>.gguf --suite app_v8/test --output runs/eval-app.json
```

Ship only if the distill score improves and the app score doesn't drop. Then hand Claude the
`.gguf` file. It gets uploaded as a new `models-v2` release, and `ModelDownloads.kt` (file name,
size, SHA-256, URL) is updated so phones download the new Fily.

## What to expect

- Better answers to open questions about the open file: shorter, cited, and saying *not found*
  honestly instead of guessing.
- Fily is still a 350M model. Distillation teaches it the shape of good answers for this app. It
  does not give it general knowledge.
- For a bigger jump, run the same pipeline with a larger LFM2.5 model (such as `LiquidAI/LFM2.5-1.2B-Instruct`) as the
  base. Expect larger downloads and slower answers on the phone.

## Trying a Qwen3 base

`kaggle_qwen.py` repeats the recipe of the shipped 700M model with a Qwen3 base and exports the GGUF files on Kaggle.
Run it once for each `SIZE`. It needs the private `fily-700-data` dataset, which also holds the trainer.

To train or export a Qwen3 base on this PC instead, prepare it first. `prepare_qwen.py` replaces its chat template with
the plain ChatML that `FilyPrompt.render` sends. Set the label so the files are named after the right size:

```powershell
python prepare_qwen.py 0.6B "$HOME\Downloads\Qwen3-0.6B"
$env:FILY_BASE_MODEL = "$HOME\Downloads\Qwen3-0.6B"; $env:FILY_LABEL = "0.6B"
python export_quantized.py --adapter runs/fily-qwen-0.6B --output exports/fily-qwen-0.6B
```

An LFM2 adapter can't be loaded onto a Qwen base, so these runs start fresh. Compare speed and the phone probe
with the shipped model before replacing it.
