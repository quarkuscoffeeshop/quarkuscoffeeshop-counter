# quarkusdroneshop-counter

Quarkus ベースの注文調整マイクロサービス。Web サービスから受け取った注文を PostgreSQL に記録し、QDCA10・QDCA10Pro の各ドリンク製造マイクロサービスへルーティングします。製造完了イベントを受け取り、Web サービスへ結果を通知します。

- **バージョン**: 5.2.1
- **Quarkus**: 3.36.3

## アーキテクチャ

```
quarkusdroneshop-web
    │  orders-in ──▶
    ▼
quarkusdroneshop-counter        (orders-in を DB に記録)
                         ──▶ web-updates ──▶ quarkusdroneshop-web
                         ◀── orders-up  (= dataproduct-order-events。製造完了のイベント)
                    ──PostgreSQL──▶ droneshopdb

QDCA10 / QDCA10pro への新規注文の通知 (旧 `qdca10-in` / `qdca10pro-in`) は廃止した。
OrderEvents (`orders-in` を読む Flink ジョブ) が `ORDER_PLACED` として再発行し、製造側 (qdca10 / qdca10pro) はそれを購読する。
```

## Kafka トピック

| チャネル | dev トピック | prod トピック | 方向 |
|---|---|---|---|
| orders-in | `orders-in` | `orders-in` | 受信 (注文の正本は counter。データプロダクト経由にしない) |
| orders-up | `dataproduct-order-events` | `dataproduct-order-events` (Avro、Apicurio) | 受信 |
| web-updates | `web-updates` | `web-updates` | 送信 |

## ローカル開発

```shell
git clone https://github.com/quarkusdroneshop/quarkusdroneshop-support.git
cd quarkusdroneshop-support
docker compose up

cd ../quarkusdroneshop-counter
./mvnw clean compile quarkus:dev
```

## Kafka トピック確認

```shell
kafka-console-consumer --bootstrap-server localhost:9092 --topic orders-in --from-beginning
kafka-console-consumer --bootstrap-server localhost:9092 --topic web-updates --from-beginning
kafka-console-consumer --bootstrap-server localhost:9092 --topic dataproduct-order-events --from-beginning
```

## 環境変数 (本番)

| 変数名 | 説明 |
|---|---|
| `KAFKA_BOOTSTRAP_URLS` | Kafka ブローカー URL |
| `APICURIO_REGISTRY_URL` | Apicurio Registry の URL (`dataproduct-order-events` の Avro 読み取りに必要。未設定・空だと再起動を繰り返すことがある) |
| `POSTGRESQL_JDBC_URL` | PostgreSQL JDBC URL |
| `POSTGRESQL_USER` | DB ユーザー名 |
| `POSTGRESQL_PASSWORD` | DB パスワード |

## パッケージング

```shell
# ネイティブビルド
./mvnw clean package -Pnative -Dquarkus.native.container-build=true

# Docker イメージ作成
docker build -f src/main/docker/Dockerfile.native -t <REGISTRY>/quarkusdroneshop-counter .

# 実行
docker run -i --network="host" \
  -e KAFKA_BOOTSTRAP_URLS=localhost:9092 \
  -e POSTGRESQL_JDBC_URL="jdbc:postgresql://localhost:5432/droneshopdb?currentSchema=droneshop" \
  -e POSTGRESQL_USER=droneshopuser \
  -e POSTGRESQL_PASSWORD=redhat-21 \
  <REGISTRY>/quarkusdroneshop-counter:latest
```

## 参考

- [Quarkus](https://quarkus.io/)
- [quarkusdroneshop.github.io](https://quarkusdroneshop.github.io)

## 工場連携 (生産管理との接続と注文追跡)

環境変数 `DRONESHOP_FACTORY_ENABLED=true` で有効になります。既定は無効で、今までと同じ動きです。

| 向き | トピック |
| --- | --- |
| 受信 | `cmd-production-order-reply`、`dataproduct-production-plan`、`dataproduct-process-progress`、`dataproduct-production-result` (それぞれ `.dlq` に退避) |
| 送信 | `cmd-production-order`、`orders-up`、`eighty-six`、`dataproduct-order-tracking`、`web-updates` |

- API: `GET /api/orders/{orderId}`、`GET /api/orders/{orderId}/timeline` (無効のときは 404)。認証はないので、外部に公開しないでください。
- スキーマ: `src/main/resources/avro/`。アプリは登録しません。
- レプリカは 1 の前提です。

有効にする前に必要なこと:

1. qdca10 / qdca10pro を止める (完了の通知が二重になるため)。
2. `src/main/resources/db/factory-integration.sql` を流す。
3. 上の受信・送信・`.dlq` のトピックを作る。
4. 送信と受信のスキーマを Apicurio に登録する。
