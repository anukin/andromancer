# Local models

Start with Qwen3 1.7B if you want a small trial. Download size does not tell you how fast a model will run. A larger model can exceed the available RAM or the 50-second native generation limit. Use the built-in design if a request stalls.

## Supported files

The picker lists a curated set of single-file GGUF models. Each link points to the exact revision used by the app. Check the model card and license before downloading.

| Model | Pinned file on Hugging Face | Bytes | Free space for a new private copy |
| --- | --- | ---: | ---: |
| Qwen3 1.7B | [Qwen3-1.7B-Q4_K_M.gguf](https://huggingface.co/ggml-org/Qwen3-1.7B-GGUF/blob/daeb8e2d528a760970442092f6bf1e55c3b659eb/Qwen3-1.7B-Q4_K_M.gguf) | 1,282,439,264 | 1.9 GB |
| Qwen3 4B | [Qwen3-4B-Q4_K_M.gguf](https://huggingface.co/Qwen/Qwen3-4B-GGUF/blob/bc640142c66e1fdd12af0bd68f40445458f3869b/Qwen3-4B-Q4_K_M.gguf) | 2,497,280,256 | 3.1 GB |
| DroidSenior 7B | [DroidSenior-7B-v3.Q4_K_M.gguf](https://huggingface.co/mradermacher/DroidSenior-7B-v3-GGUF/blob/fc32daee8f8d0351e02515bca4b0404abc5a880d/DroidSenior-7B-v3.Q4_K_M.gguf) | 4,683,075,232 | 5.3 GB |
| Qwen3 8B · HF | [Qwen3-8B-Q4_K_M.gguf](https://huggingface.co/Qwen/Qwen3-8B-GGUF/blob/7c41481f57cb95916b40956ab2f0b139b296d974/Qwen3-8B-Q4_K_M.gguf) | 5,027,783,488 | 5.6 GB |

Space estimates include 512 MiB of headroom and round up to the next tenth of a decimal GB. Importing from Downloads requires space for both the original and the private copy. Hub writes a download to a private partial file, checks the whole file and renames it in place.

The original Qwen3 8B import is a separate 5,225,374,496-byte file. Select **Qwen3 8B · HF** for the smaller Hugging Face artifact. The two versions have different checksums and storage slots. An existing selection in Personal remains valid across an in-place update with the same signing key.

## What you can try offline

These examples ran in Hub on an Android 15 ARM64 emulator with networking disabled after the downloads. They are individual trials with synthetic records. Results can vary with a different request or device.

| Model | Request | Result after an app restart |
| --- | --- | --- |
| Qwen3 1.7B | Track period starts and estimate the next date. Prevent duplicate dates. | A tracker called Monitoring used two dates 28 days apart to estimate the next date. |
| Qwen3 4B | Create a reading journal with title author and pages read. Show the total pages read. | Two entries of 32 and 17 pages totaled 49. |
| DroidSenior 7B | The same reading journal request | A separate journal with the same title totaled 36 pages from entries of 23 and 13. |
| Qwen3 8B · HF | Make an expense tracker with date category and amount. Show the total amount. | An Overview tab showed 15.75 for entries of 12.50 and 3.25. |

If the preview has tabs, open **Add** to enter a record. A successful preview means the design passed the app’s checks. Verify the fields and calculations yourself before entering real data.

### SHA-256

```text
d2387ca2dbfee2ffabce7120d3770dadca0b293052bc2f0e138fdc940d9bc7b5  Qwen3-1.7B-Q4_K_M.gguf
7485fe6f11af29433bc51cab58009521f205840f5b4ae3a32fa7f92e8534fdf5  Qwen3-4B-Q4_K_M.gguf
d98cdcbd03e17ce47681435b5150e34c1417f50b5c0019dd560e4882c5745785  Qwen3-8B-Q4_K_M.gguf
c845ca47ae3b2c6e61969b279e6ae7f04622b27d66e6e1a0d32fc79679b59e14  DroidSenior-7B-v3.Q4_K_M.gguf
a3de86cd1c132c822487ededd47a324c50491393e6565cd14bafa40d0b8e686f  qwen3-8b.gguf (original import only)
```

## Downloads and storage

- Hub makes anonymous HTTPS requests for file segments of at most 128 MiB. It sends no account token, prompt, saved design or records. You may incur mobile data charges.
- **Pause** or leave the app to stop a transfer. Reopen that model and choose **Resume**, including after an interruption or an app restart. Each request starts at the next saved byte. If all bytes are present, **Verify download** checks them offline. **Start over** asks before replacing a partial download.
- **Discard download** removes only the selected partial file after confirmation. **Details → Remove model** removes only the installed copy after confirmation. Removing the active model returns app requests to built-in rules. Your saved apps still work.
- The app checks size and SHA-256 before accepting an import or a download, and checks the opened file again at inference time. A failed transfer leaves the previous installation in place.

## Adding a model to the source

Review the model license and compatibility with the pinned llama.cpp engine. Choose a stable enum name, a new private filename and an exact revision, byte count and SHA-256 in [PhoneModel.kt](../launcher/src/main/java/dev/andromancer/launcher/PhoneModel.kt). Keep the old identifiers for existing installations. An arbitrary GGUF may need a different chat template, grammar, tokenizer or native engine. Verify inference and the generated designs on Android before offering a new model.

The [Hub transport](../launcher/src/hub/java/dev/andromancer/launcher/HuggingFaceTransport.kt) handles network requests. [HubDownloads](../launcher/src/hub/java/dev/andromancer/launcher/HubDownloads.kt) handles private staging and resumption. [LocalInference](../launcher/src/main/java/dev/andromancer/launcher/LocalInference.kt) verifies the file and runs generation. The offline package compiles a separate provider without the Hub implementation.
