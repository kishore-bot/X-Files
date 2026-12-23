"""Download a Qwen3 base for Fily and give it the app's own chat format.

FilyPrompt.render sends plain ChatML. Qwen's template rewrites tool turns as user turns and inserts
<think> blocks, so training on it would teach a format the app never sends. Every script here reads the
template from the base folder, so replacing it there keeps training, evaluation and calibration aligned.
"""
import argparse
from pathlib import Path

MODELS = {"0.6B": "Qwen/Qwen3-0.6B", "1.7B": "Qwen/Qwen3-1.7B"}
APP_CHATML = (
    "{% for message in messages %}<|im_start|>{{ message['role'] }}\n{{ message['content'] }}<|im_end|>\n{% endfor %}"
    "{% if add_generation_prompt %}<|im_start|>assistant\n{% endif %}"
)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("size", choices=MODELS)
    parser.add_argument("output", help="Folder for the base model")
    args = parser.parse_args()
    from huggingface_hub import snapshot_download
    from transformers import AutoTokenizer

    snapshot_download(MODELS[args.size], local_dir=args.output)
    (Path(args.output) / "chat_template.jinja").write_text(APP_CHATML, encoding="utf-8", newline="\n")
    turns = [{"role": "system", "content": "s"}, {"role": "user", "content": "u"},
             {"role": "assistant", "content": "a"}, {"role": "tool", "content": "t"}]
    rendered = AutoTokenizer.from_pretrained(args.output, local_files_only=True).apply_chat_template(
        turns, tokenize=False, add_generation_prompt=True)
    expected = "".join(f"<|im_start|>{t['role']}\n{t['content']}<|im_end|>\n" for t in turns) + "<|im_start|>assistant\n"
    if rendered != expected:
        raise ValueError(f"The tokenizer doesn't render the app's format: {rendered!r}")
    print(f"{MODELS[args.size]} is ready in {args.output}")


if __name__ == "__main__":
    main()
