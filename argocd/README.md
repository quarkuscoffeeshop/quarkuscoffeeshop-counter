# 品質ゲートと ArgoCD によるリリース (counter)

品質ゲートを通ったイメージだけを、人の承認なしで、リリースします。通らなかったときは、人が判断して、ArgoCD で Sync します。
仕組みは `quarkusdroneshop-web` と同じです (`quarkusdroneshop-web/argocd/README.md` を参照)。違うのは、candidate の隔離です。

| パス | 内容 |
|---|---|
| `deploy/base/` | 本番扱いの `counter` (Deployment・Service・Route)。ArgoCD が管理する |
| `deploy/candidate/` | テスト専用の `counter-candidate`。Pipeline が起動し、終わったら消す (ArgoCD の管理外) |
| `argocd/application.yaml` | ArgoCD の Application。自動 Sync は、設定しない |
| `argocd/rbac.yaml` | Pipeline が、Application を更新・Sync できるようにする (web と同じ内容) |

## なぜ candidate を隔離するか

`counter` は、本番の Kafka を読み、DB に注文を書きます。candidate をそのままつなぐと、実際の注文を横取りするか、二重に処理します。
`web` のように、Kafka のグループを分けるだけでは、防げません。そのため、次のように、本番から切り離します。

1. **Kafka を読まない**: `orders-in` と `orders-up` の受信を、環境変数で無効にする
2. **Kafka への書き込み先を分ける**: `web-updates` の送信先を、`web-updates-candidate` にする (本番の `web` の画面に、届かない)
3. **DB を分ける**: 専用のスキーマ `droneshop_candidate` を使う。Pipeline が、作り直し、終わったら消す。テーブルは、`counter` (Hibernate) が作る

本番のスキーマ `droneshop` には、触れません (スキーマ名は、Pipeline の中で、固定です)。

## 導入 (クラスタごとに 1 回。クラスタを変更する作業)

`quarkusdroneshop-web/argocd/README.md` の導入 (OpenShift GitOps、ラベル、`rbac.yaml`) が、済んでいること。そのうえで、

1. `oc apply -f argocd/application.yaml`
2. すでに動いている `counter` (`oc new-app` で作ったもの) の引き継ぎ:
   環境変数が、値の直書き (`value`) になっているため、そのままでは、ArgoCD が、ConfigMap から読む形 (`valueFrom`) に、変えられません。
   Deployment `counter` を 1 回だけ削除し、すぐに、Application を Sync してください (Service と Route は、そのまま引き継ぎます)。
   `counter` が、数十秒、止まります。

## 人が判断して Sync するとき

Application `quarkusdroneshop-counter` を、ArgoCD の画面で開き、注釈 `quarkusdroneshop.io/report-url` のレポートを確認してから、Sync します。
