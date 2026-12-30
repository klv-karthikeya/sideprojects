# devtools

## Install everything

```sh
./install.sh
```

It puts every command in `~/.local/bin`, downloads the speech model if it is missing (2.3 GB), sets up fish and links the skills into your coding agents.
Run it again after changing a tool. If a part fails, the rest still installs and the problems are listed at the end.

## gh-wrapper

### What is gh-wrapper?

[gh-wrapper](gh-wrapper/) gets GitHub events (comments, reviews, CI results, merges) to your coding agent while the agent is idle.
It does the polling, so the agent makes no model calls while it waits, and that saves tokens.

It is just a Python file that wraps the GitHub CLI, so make sure you have the [GitHub CLI](#dependencies) installed.
Setup and commands are in its [README](gh-wrapper/README.md).

## transcribe

[transcribe](transcribe/) turns any audio or video file into text on your own machine. Setup is in its [README](transcribe/README.md).

## transcribe-agent

[transcribe-agent](transcribe-agent/) writes a transcript beside every audio file in a folder that has none. `init` keeps watching the folder, `run` does it once.
It uses `transcribe` above. Commands are in its [README](transcribe-agent/README.md).

## The models folder is not in GitHub

`models/` is in `.gitignore` on purpose. It holds the downloaded model weights (GGUF files and the like), which are gigabytes each, so they stay on your machine and never go to GitHub.
After a fresh clone the folder is missing. Run `./install.sh` to download them again.

## Dependencies

- [GitHub CLI](https://cli.github.com) (`gh`), installed and logged in with `gh auth login`
- `ffmpeg`, `llama-server` (llama.cpp) and `hf` (Hugging Face CLI) for `transcribe`
- `bwrap` (bubblewrap) for the sandbox, `pasta` (passt) for `persistent-agent`
