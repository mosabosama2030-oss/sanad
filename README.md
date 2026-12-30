# سند · Sanad

An Android app for chatting in Arabic with a language model that runs on the phone itself. A conversation needs no account, no server and no network: the model and the app's own answer data live on the device.

Sanad is a derivative work of [SmolChat-Android](https://github.com/shubham0204/SmolChat-Android) (Apache 2.0). `NOTICE` carries the attribution, `LICENSE` the terms, and the upstream revision history is kept in this repository.

## What it does

- **Chat with a local model.** Models are GGUF files, downloaded in the app or imported from storage, and run through llama.cpp on the device.
- **Answer without a model.** The app carries its own Arabic answer engine (`SanadEngine`, reading `app/src/main/assets/corpus`, `knowledge` and `context`): short Egyptian-Arabic answers for work, time, general questions and small talk, computed on the phone with no model loaded. The contract the engine is built against is `docs/brain-interface-ar.md`.
- **The rest of the app** comes from upstream SmolChat: speech input, text-selection hand-off, a Quick Settings tile, and an OpenAI-compatible local server that serves a web chat page (`app/src/main/assets/web_chat.html`).

## Layout

| Path | What is there |
|---|---|
| `app/` | the Android app: Compose UI, chat, the Sanad engine, corpus and knowledge data |
| `smollm/` | JNI bindings and the C++ inference code around llama.cpp |
| `smolvectordb/` | on-device vector store |
| `hf-model-hub-api/` | model search and download client |
| `docs/` | design and operations notes, mostly in Arabic |
| `training/`, `tools/`, `website/` | training data and scripts, maintenance scripts, project page |

## Build

Requirements: Android Studio, JDK 17, and Android NDK `27.2.12479018` (pinned in `app/build.gradle.kts`); `minSdk` is 26.

```
git clone --depth=1 https://github.com/mosabosama2030-oss/sanad
cd sanad
git submodule update --init --recursive
```

The llama.cpp sources come from the submodule, so the clone is not buildable without that second command. Then open the project in Android Studio, or build from the command line:

```
./gradlew :app:assembleDebug
```

## Continuous integration

- `build-debug-apk.yml` builds debug APKs for the device ABIs on every push to `main` and every pull request, and publishes them to a GitHub release. Markdown and `docs/` changes are ignored, so a documentation commit does not start a build.
- `unit-tests.yml` runs the JVM unit tests on `main` and on pull requests.
- `build_and_release.yml` builds a release APK on `feature/**` branches and `v*` tags.

The package name in the source tree is still upstream's `io.shubham0204.smollmandroid`. The debug build rewrites it to `com.sanad.chat` and the app label to `Sanad` before building, so the APK carries the Sanad identity while the source keeps upstream's names readable.

## Docs

`docs/plan-ar.md` (the layer plan and what is done in each), `docs/model-guide-ar.md` (which model to run on which phone), `docs/eval-ar.md` (the Arabic evaluation set), `docs/learning-loop-ar.md`, `docs/release-checklist.md`, `docs/build_arm_flags.md`, `docs/ram_compatibility_estimation.md`, `docs/update_llamacpp_submodule.md`.

## License

Apache License 2.0, see `LICENSE`; attribution in `NOTICE`.
