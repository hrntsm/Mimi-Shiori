# みみしおりの開発・コントリビューション

## 開発環境

- JDK 17
- Android SDK Platform 37 と Build Tools 37.0.0
- Android NDK `28.2.13676358` と CMake `3.22.1`
- Android 17以降のarm64実機。Pixel 7（Android 16）には後述のデバッグビルドを使用します。

Android SDKの場所は `ANDROID_HOME` またはルートの `local.properties` の `sdk.dir` で指定してください。ローカルのSDKパスや署名鍵はコミットしません。初回はGradle・ネイティブ依存の取得にネット接続が必要です。

## ビルドとテスト

リポジトリのルートで、Gradle Wrapperを使います。

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

Windows PowerShell:

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

通常版の出力は `app/build/outputs/apk/debug/app-debug.apk` です。Pixel 7（Android 16）には `:app:assemblePixel7Debug` を使います。出力は `app/build/outputs/apk/pixel7Debug/app-pixel7Debug.apk` です。通常版とアプリIDが異なるため、モデルと録音の保存先も別々です。

JVMテストはモデルなしで実行できます。PC上で実モデルを読み込むテストは `MIMI_HOST_MODELS` と `MIMI_HOST_JNI` を指定した場合だけ実行されます。実機の最初の確認には、設定の **「開発用の計測」** から同梱の短い固定WAVを使用できます。

実機へのインストール、モデルの取得、比較・ログ集計の手順は [Phase 1開発手順](docs/development/phase1.md) を参照してください。ASRの正式比較先はXperia 1 VIIIで、Pixel 7の結果とは区別します。

## 変更を送るとき

1. 変更の目的と範囲を明確にし、関連する[製品仕様](docs/SPEC.md)・[用語](docs/CONTEXT.md)・[デザイン](docs/design/TonMana.md)を確認します。
2. [AGENTS.md](AGENTS.md) の実装方針に沿い、変更箇所に関係するテストや実機操作で確認します。
3. PRには変更した理由、確認手順、結果を記載します。実機を使った場合は端末とAndroidのバージョンを添えてください。

APK、モデル、署名鍵、個人の録音・字幕・計測ZIPはコミットや公開Issueへの添付をしないでください。再現に素材が必要な場合は、同梱サンプルなど公開可能な素材を使用してください。

## ディレクトリ構成

| 場所 | 内容 |
| --- | --- |
| `app/` | Androidアプリ、ネイティブ推論、テスト |
| `docs/` | 製品仕様と用語、`design/` にデザインと素材、`development/` に手順と計測記録 |
| `tools/` | 計測結果の集計スクリプト |
| `gradle/` | Gradle Wrapperの設定と起動用ファイル |
