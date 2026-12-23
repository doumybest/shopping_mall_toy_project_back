# ソソマーケット バックエンド

ソソマーケットは、日本語・日本円に対応した学習用のオンラインショップです。このバックエンドは、商品閲覧からメール認証付きの会員登録、カート、模擬決済による注文、ポイント精算、購入者レビューまでを REST API で提供します。一般会員は自分の注文やポイント履歴を確認でき、管理者は商品情報と在庫を管理できます。配送先管理、商品オプション、先着クーポン、入出庫履歴と期間別の売上比較にも対応します。[画面の操作手順](../front/README.md#5-実装済み機能)も参照してください。

バックエンドは Java 21、Spring Boot 4.1.2、Spring Security、Spring Data JPA（Hibernate）、Maven で構成されています。標準のデータベースは Oracle で、ローカルデモと自動テストでは H2 を使用します。画面は兄弟ディレクトリ `../front` の Vue 3 アプリにあり、開発時は Vite が `/api` をバックエンドに転送します。

決済は模擬専用です。カード番号の収集や、クレジットカード・PayPay・Toss Payments などの決済サービスとの通信は行いません。

## 環境設定と起動

### 1. 必要なツールと実行モード

- バックエンドには JDK 21 と Maven が必要です。Maven Wrapper は同梱されていません。コマンドラインで Maven を使えない場合は IntelliJ IDEA の内蔵 Maven を利用できます。
- Oracle モードでは Oracle Database と、SQL スクリプトを実行できるクライアント（例として SQL Developer）が必要です。
- 実際にメールを送って新規会員登録を試す場合は SMTP の設定が必要です。

| プロファイル | データベース | 用途 |
| --- | --- | --- |
| 未指定 | Oracle | 標準モード。初回起動前にスキーマを手動で作成します。 |
| `demo` | H2 ファイル DB（Oracle 互換モード） | Oracle を使わずに API や画面を確認できます。作業ディレクトリを `back` にすると `back/data/mall.mv.db` に保存され、再起動後もデータが残ります。Oracle とのデータ移行は自動では行われません。 |
| `test` | H2 インメモリ DB（Oracle 互換モード） | 自動テスト専用です。テスト用の管理者設定は実環境で使わないでください。 |

### 2. Oracle の初期設定

1. SQL Developer で、例として `localhost:1521/FREEPDB1` に `SYSTEM` で接続します。`FREEPDB1` はこのプロジェクトの既定の PDB サービスです。環境に応じて接続先を変更してください。Oracle Free のルートサービス `FREE` とは接続先が異なります。
2. 接続先の PDB を確認し、アプリ専用の `mall` ユーザーが存在しない場合に限り、次の SQL で作成します。例のパスワードは自分で決めた値に置き換え、ソースや Git に保存しないでください。

   ```sql
   SELECT SYS_CONTEXT('USERENV', 'CON_NAME') AS container_name FROM dual;

   CREATE USER mall IDENTIFIED BY "ReplaceWithYourOwnPassword"
     DEFAULT TABLESPACE users QUOTA 100M ON users;
   GRANT CREATE SESSION, CREATE TABLE, CREATE SEQUENCE, CREATE PROCEDURE TO mall;
   ```

3. `mall` で同じ PDB に接続します。**新規環境**では [schema-oracle.sql](src/main/resources/db/schema-oracle.sql) を SQL Developer のスクリプト実行（F5）で一度実行します。初期スキーマには現行の定義が含まれます。 **新規インストールはこのファイルだけで完了します。** V13 までの全18テーブルと入出庫プロシージャを含むため、手順4は不要です。
4. **既存環境**では、導入済みの変更を確認し、未適用で対象となる次の SQL をバージョン順に手動実行します。

   | SQL | 変更内容 |
   | --- | --- |
   | [V2__email_verification_oracle.sql](src/main/resources/db/migrations/V2__email_verification_oracle.sql) | メール認証と送信制限のテーブル、会員のメール認証日時列を追加します。 |
   | [V3__japanese_store_oracle.sql](src/main/resources/db/migrations/V3__japanese_store_oracle.sql) | 旧初期データに一致する管理者表示名とサンプル商品を日本語表記に更新します。 |
   | [V4__yen_only_oracle.sql](src/main/resources/db/migrations/V4__yen_only_oracle.sql) | 日本円固定に伴い通貨識別列を削除します。スクリプトは `MALL`／`FREEPDB1` への接続と既存データの条件を確認します。金額の換算は行いません。 |
   | [V5__events_shipping_oracle.sql](src/main/resources/db/migrations/V5__events_shipping_oracle.sql) | 配送ステータス、イベント、会員クーポンを追加します。既存注文は発送準備中、クーポン割引なしで初期化されます。 |
   | [V6](src/main/resources/db/migrations/V6__event_images_oracle.sql) → [V7](src/main/resources/db/migrations/V7__event_deletion_oracle.sql) | イベント画像、イベント削除 |
   | [V8](src/main/resources/db/migrations/V8__product_returns_oracle.sql) | 注文明細ごとの返品 |
   | [V9](src/main/resources/db/migrations/V9__catalog_search_oracle.sql) | 商品検索用の `search_text`。初回起動時に既存商品の検索テキストを生成します。 |
   | [V10](src/main/resources/db/migrations/V10__support_members_oracle.sql) | 問い合わせ・チャット、会員の購入制限理由 |
   | [V11](src/main/resources/db/migrations/V11__store_features_oracle.sql) | 商品オプション、先着枚数、配送先、入出庫履歴、検索用インデックス |
   | [V12](src/main/resources/db/migrations/V12__receive_stock_oracle.sql) | 入庫用 PL/SQL プロシージャ MALL_RECEIVE_STOCK |
   | [V13](src/main/resources/db/migrations/V13__release_stock_oracle.sql) | 出庫用 PL/SQL プロシージャ MALL_RELEASE_STOCK |

**既存環境の更新例**

1. V11 適用済みなら V12 → V13、V12 適用済みなら V13 のみを実行します。V8 から更新する場合は先に V9 → V10 → V11 を適用します。既存 DB に初期スキーマを再実行しないでください。
2. プロシージャ作成権限がなければ、同じ PDB に SYSTEM で接続して `GRANT CREATE PROCEDURE TO mall;` を実行します。
3. `mall` で未適用のスクリプトを順に F5 で実行します。次の SQL で2件とも `VALID` であることを確認し、バックエンドを再起動します。

```sql
SELECT object_name, status FROM user_objects
WHERE object_type = 'PROCEDURE'
  AND object_name IN ('MALL_RECEIVE_STOCK', 'MALL_RELEASE_STOCK');
```

#### 起動時に列が見つからない場合

`missing column [blacklist_reason] in table [mall_members]` が出たら、アプリと同じ PDB・ユーザーで以下を実行します。既定の接続先は `FREEPDB1`、ユーザーは `MALL` です。

```sql
SELECT USER, SYS_CONTEXT('USERENV', 'CON_NAME') AS pdb_name FROM dual;
SELECT table_name, column_name FROM user_tab_columns
WHERE (table_name = 'MALL_MEMBERS' AND column_name = 'BLACKLIST_REASON')
   OR (table_name = 'MALL_PRODUCTS' AND column_name IN ('SEARCH_TEXT', 'VARIANT_ROOT'))
   OR (table_name = 'MALL_EVENTS' AND column_name = 'ISSUE_LIMIT');
SELECT table_name FROM user_tables WHERE table_name IN
  ('MALL_SUPPORT_THREADS','MALL_SUPPORT_MESSAGES','MALL_ADDRESSES','MALL_STOCK_LOG');
```

`BLACKLIST_REASON` は V10、`VARIANT_ROOT` と `ISSUE_LIMIT` は V11 で追加されます。上の確認結果が列4件・テーブル4件に満たない場合は該当する SQL と照合します。途中まで適用済みの場合は、既存の列・テーブル・索引を確認し、不足する定義だけを適用してください。

Oracle モードでは SQL の自動初期化を無効にしています。起動時に Hibernate の `ddl-auto=validate` がエンティティとスキーマの整合性を検証します。JPA への移行自体に追加 SQL は不要です。H2 デモでは起動時に `schema-h2.sql` を実行します。

### 3. 環境変数

郵便番号検索にはサーバーから [ZipCloud](https://zipcloud.ibsnet.co.jp/doc/api) への HTTPS 通信が必要です。外部に渡す値は郵便番号7桁のみです。接続タイムアウトは4秒、リクエストのタイムアウトは6秒です。検索できない場合も住所を手入力できます。

IntelliJ IDEA の実行構成に設定するか、Maven や Java を起動するシェルの環境変数として設定します。`.env` ファイルを置くだけでは Spring Boot に読み込まれません。

| 変数 | 既定値・設定内容 |
| --- | --- |
| `DB_URL` | `jdbc:oracle:thin:@localhost:1521/FREEPDB1`。Oracle の接続先に合わせます。 |
| `DB_USERNAME` | `mall`。Oracle のアプリ用ユーザーです。 |
| `DB_PASSWORD` | 既定は空欄。Oracle ユーザーのパスワードを設定します。 |
| `PORT` | `8080`。バックエンドの HTTP ポートです。 |
| `COOKIE_SECURE` | `false`。HTTPS で運用する場合は `true` に設定します。 |
| `MALL_DEMO_SEED` | 既定は無効。`demo` プロファイルで `true` にすると、未投入の H2 にサンプル会員・商品・注文を追加します。`demo,demo-data` で起動する場合は設定を省略できます。 |
| `MALL_ADMIN_EMAIL` | 初回作成する管理者のメールアドレスです。管理者が不要なら設定を省略できます。 |
| `MALL_ADMIN_PASSWORD` | 新規管理者のログイン用パスワードです。10〜64文字かつ UTF-8 で72バイト以内です。 |
| `MAIL_HOST` | SMTP サーバーのホスト名です。Gmail の例は `smtp.gmail.com` です。 |
| `MAIL_PORT` | `587`。SMTP サーバーに合わせて設定します。 |
| `MAIL_USERNAME` | SMTP 認証用のユーザー名です。Gmail では送信用アドレスを指定します。 |
| `MAIL_PASSWORD` | SMTP 認証用のパスワードです。Gmail では発行したアプリパスワードを使用します。 |
| `MAIL_FROM` | 送信元アドレスです。省略時は `MAIL_USERNAME` を使用します。 |
| `MAIL_SMTP_AUTH` / `MAIL_STARTTLS` | いずれも既定は `true`。SMTP 認証と STARTTLS の設定です。 |

指定したメールアドレスの管理者がすでに存在する場合、起動時にパスワードは上書きされません。同じアドレスが一般会員に使われている場合は、権限を変更せず起動を中断します。作成済みの管理者は設定を外しても DB に残ります。商品テーブルが空なら、起動時に日本語のサンプル商品が6件登録されます。

SMTP 設定は Oracle とデモのどちらでも新規会員登録に必要です。Gmail のアプリパスワードの準備、疎通確認、送信エラーの確認手順は [Gmail の設定手順](docs/GMAIL_SETUP.md) を参照してください。DB や SMTP のパスワードはバックエンド側で管理し、フロントエンドの `VITE_*` 変数には設定しないでください。

### 4. PowerShell から起動・確認

以下の Maven コマンドは `pom.xml` のある `back` で実行します。

```powershell
java -version
mvn -version
mvn test
```

<a id="demo-server"></a>

#### H2 デモを起動する

`demo` プロファイルは [application-demo.yml](src/main/resources/application-demo.yml) の `jdbc:h2:file:./data/mall;MODE=Oracle;DATABASE_TO_LOWER=TRUE` に接続します。作業ディレクトリが `back` なら保存先は `back/data/mall.mv.db` です。サンプルと、デモ上で作成した注文・返品は再起動後も残ります。`data/` は Git の管理外です。E2E・受入テストは専用の H2 メモリー DB を使用します。

**既存の画面をデモに切り替える場合**は、通常のバックエンドを止め、`back` から同じポートで起動します。

```powershell
Set-Location 'C:\WorkSpace\shopping_mall_test\back'
$env:PORT = '8080'
mvn spring-boot:run "-Dspring-boot.run.profiles=demo"
```

**通常環境と同時に使う場合**は、通常のバックエンドを8080で動かしたまま、デモ専用の PowerShell タブで次を実行します。`SERVER_ADDRESS` はデモ用バックエンドの待受先をこのPCに限定します。

```powershell
Set-Location 'C:\WorkSpace\shopping_mall_test\back'
$env:PORT = '18082'
$env:SERVER_ADDRESS = '127.0.0.1'
mvn spring-boot:run "-Dspring-boot.run.profiles=demo"
```

別のタブで `Invoke-RestMethod 'http://127.0.0.1:18082/api/health'` を実行してから、デモ用 Vite を `5175` で起動します。PowerShell の環境変数は設定したセッションに残るため、通常環境を起動するタブと分けてください。同じ H2 ファイルを使うデモの二重起動は避け、ファイルロックが出た場合は先に起動したデモを停止します。 [フロントエンドの転送先設定](../front/README.md#demo-proxy)

**共有サンプルデータを使う場合**は、リポジトリ取得後に `back` から次を実行します。IntelliJ IDEA では Active profiles に `demo,demo-data` を指定します。

```powershell
mvn spring-boot:run "-Dspring-boot.run.profiles=demo,demo-data"
```

Git で共有する [生成コード](src/main/java/com/example/shoppingmall/common/DemoDataset.java) が、H2 に会員100人、15カテゴリーの商品210点、注文300件を初回だけ追加します。空のデモ DB では基本商品6点を含めて216件になります。固定シードから商品・会員・注文内容を再現し、注文日時は初回起動日を基準に設定します。会員は `demo-shop-001@example.test` ～ `demo-shop-100@example.test`、パスワードは `DemoShop2026!` です。

`demo-data` はサンプル投入を有効にします。既存の方法として、`demo` プロファイルに `MALL_DEMO_SEED=true` を指定しても同じデータが生成されます。投入後は `demo` だけで再開できます。各開発者が作成した注文・返品や管理者は、その開発者のローカル H2 ファイルに保存されます。

**管理画面を使う場合**は、デモ用バックエンドの起動前に `MALL_ADMIN_EMAIL` と `MALL_ADMIN_PASSWORD` を設定し、H2 側に管理者を作成します。IntelliJ IDEA ではデモ用実行構成の `Environment variables` に `MALL_ADMIN_EMAIL=demo-admin@example.test` と、任意の10〜64文字のパスワードを `MALL_ADMIN_PASSWORD` として設定してから起動します。管理者はデモ DB に保存されます。ログイン後に「商品管理」から「売上」と「返品」を利用できます。サンプル会員でのログインには SMTP 設定を省略でき、新規会員のメール認証を試す場合は設定が必要です。

Oracle を使う場合は、接続先とパスワードを設定し、プロファイルを指定せずに起動します。パスワードはプロンプトから入力します。

```powershell
$env:DB_URL = 'jdbc:oracle:thin:@localhost:1521/FREEPDB1'
$env:DB_USERNAME = 'mall'
$env:DB_PASSWORD = (Get-Credential -UserName 'mall' -Message 'Oracle のパスワードを入力').GetNetworkCredential().Password
mvn spring-boot:run
```

別のターミナルで稼働確認を行います。既定ポートでは `status` が `UP`、`paymentMode` が `MOCK` と返ります。

```powershell
Invoke-RestMethod 'http://localhost:8080/api/health'
```

JAR を作成して起動する場合は、次のコマンドを使います。Oracle で起動する場合は環境変数を設定し、`--spring.profiles.active=demo` を外します。

```powershell
mvn clean package
java -jar target/shopping-mall-0.1.0-SNAPSHOT.jar --spring.profiles.active=demo
```

画面の起動手順はフロントエンド側に記載しています。 [フロントエンド README](../front/README.md)

### 5. IntelliJ IDEA から起動

1. `back/pom.xml` を Maven プロジェクトとして開き、Maven ツールウィンドウからプロジェクトを再読み込みします。
2. Project SDK と実行環境の JRE に JDK 21 を指定します。
3. `Run → Edit Configurations` で `ShoppingMallApplication` の実行構成を作成し、作業ディレクトリを `back` に設定します。
4. `Environment variables` に必要な環境変数を入力します。`Active profiles` は Oracle なら空欄、H2 なら `demo` にします。
5. `ShoppingMallApplication.main` を実行し、`/api/health` の応答を確認します。テストは Maven ツールウィンドウの `Lifecycle → test` から実行できます。

通常環境とデモを切り替える場合は、実行構成を複製して `ShoppingMall Demo` として保存できます。`Active profiles` に `demo` を設定します。その欄がない場合は環境変数 `SPRING_PROFILES_ACTIVE=demo` を使います。作業ディレクトリは `C:\WorkSpace\shopping_mall_test\back` にします。ポートを切り替えて使う場合は `PORT=8080`、通常環境と同時に使う場合は `PORT=18082` と `SERVER_ADDRESS=127.0.0.1` を設定します。初回のサンプル投入や管理者作成に必要な環境変数も同じ実行構成に設定できます。

## プロジェクト構成

```text
back/
├── pom.xml                                  Maven の依存関係とビルド設定
├── README.md
├── docs/
│   ├── ARCHITECTURE.md                      API・DB 構成と手動確認の手順
│   ├── GMAIL_SETUP.md                       Gmail／SMTP によるメール認証の設定
│   └── JPA_STRUCTURE.md                     JPA 実装とコードの読み方
└── src/
    ├── main/
    │   ├── java/com/example/shoppingmall/
    │   │   ├── ShoppingMallApplication.java   Spring Boot の起動クラス
    │   │   ├── auth/                        会員、認証、権限、メール認証、AddressController（配送先・郵便番号検索）
    │   │   ├── product/                     商品管理、検索、オプション・入出庫履歴
    │   │   │   ├── StockMovementController.java  管理者の入出庫 API と数量の検証
    │   │   │   └── StockMovementService.java     Oracle プロシージャ呼び出し・H2 での入出庫処理
    │   │   ├── cart/                        カートとお気に入り
    │   │   ├── order/                       注文・決済・配送、ReturnController（返品）、SalesController（売上）
    │   │   ├── event/                       イベントと会員クーポン
    │   │   ├── support/                     公開 FAQ、会員の相談履歴、管理者の受信箱と返信
    │   │   ├── review/                      購入者レビュー
    │   │   ├── health/                      稼働確認 API
    │   │   └── common/                      共通エンティティ、エラー応答、初期データ、日本語設定
    │   └── resources/
    │       ├── application.yml              共通設定と Oracle の接続設定
    │       ├── application-demo.yml         H2 ファイル DB の設定
    │       ├── application-demo-data.yml    DemoDataset の共有サンプル投入を有効化
    │       ├── ValidationMessages.properties 入力検証メッセージ
    │       └── db/
    │           ├── schema-oracle.sql        Oracle の新規スキーマ
    │           ├── schema-h2.sql            H2 の初期化
    │           ├── recover-initial-schema-oracle.sql  Oracle の初期スキーマ復旧用
    │           └── migrations/             既存 Oracle 環境向けの変更 SQL
    │               ├── V8__product_returns_oracle.sql  返品テーブル・集計用インデックス
    │               ├── V9__catalog_search_oracle.sql   正規化済み検索列
    │               ├── V10__support_members_oracle.sql  相談履歴・購入制限
    │               ├── V11__store_features_oracle.sql   オプション・配送先・入出庫履歴・先着枚数・索引
    │               ├── V12__receive_stock_oracle.sql    入庫プロシージャ
    │               └── V13__release_stock_oracle.sql    出庫プロシージャ
    └── test/
        ├── java/com/example/shoppingmall/   単体・統合テスト
        │   └── ShoppingMallIntegrationTest.java  注文・在庫・クーポンの並行処理、配送先の認可
        └── resources/application-test.yml  H2 インメモリ DB の設定
```

HTTP リクエストは Controller が受け取り、Service が業務ルールとトランザクションを管理します。Repository は JPA エンティティを介して DB にアクセスします。11個のテーブルをエンティティと `JpaRepository` に対応させています。API の入出力には DTO を使います。たとえば `ProductEntity` は DB マッピング用、`Product` レコードは商品 API の応答用です。イベントとクーポン、商品検索と推薦、売上集計、返品には `JdbcTemplate` 系の SQL 操作も使います。テストでも DB の結果確認や障害の再現に利用します。 [JPA 実装の詳細](docs/JPA_STRUCTURE.md)・[API とデータベースの構成](docs/ARCHITECTURE.md)

## データベース構成

| テーブル | 保存内容と主な制約 |
| --- | --- |
| `mall_members` | 会員のメールアドレス、パスワードハッシュ、権限、ポイント残高、メール認証日時、購入制限理由（`blacklist_reason`）。メールアドレスは一意です。 |
| `mall_support_threads` | 相談を開始した会員、種別（問い合わせ・チャット）、件名。 |
| `mall_support_messages` | 相談ごとの本文、管理者による返信かどうか、送信日時。 |
| `mall_products` | 商品名、カテゴリー、円価格、在庫、販売状態、画像情報。`variant_root` はグループの代表商品 ID。代表商品と既存の単独商品では NULL です。 |
| `mall_addresses` | 会員ごとの受取人、電話番号、住所、既定フラグ。既定の変更時は会員行をロックします。 |
| `mall_stock_log` | 商品 ID、変更前後の数量、理由、関連する注文 ID、記録日時。導入前の履歴は生成しません。 |
| `mall_cart` | 会員と商品を複合主キーとするカート明細。数量は1〜99です。 |
| `mall_wishlist` | 会員と商品を複合主キーとするお気に入り。 |
| `mall_events` | タイトル、説明、掲載期間（JST）、公開設定、割引額（円）、発行上限 `issue_limit`（既定の 0 は無制限）。 |
| `mall_event_coupons` | 会員とイベントの組み合わせごとに1件。受取時の割引額を保持します。 |
| `mall_orders` | 会員、配送先、注文・配送状態、金額、ポイント、クーポン、リクエストキー。キーは会員ごとに一意で、商品合計はクーポン割引・利用ポイント・支払額の合計に一致します。 |
| `mall_order_items` | 注文ごとの商品、注文時の商品名、単価、数量。 |
| `mall_returns` | 注文明細ごとに1件の返品。申請理由、承認・却下、返金額、返還・回収ポイントと処理後残高を保持します。 |
| `mall_payments` | 模擬決済・返金の種別、金額、参照番号。注文ごとに決済と返金をそれぞれ1件まで記録できます。 |
| `mall_point_ledger` | 注文に伴うポイントの利用・付与・返還・回収と、処理後の残高。 |
| `mall_reviews` | 会員による商品の評価と本文。会員と商品の組み合わせは一意です。 |
| `mall_email_verifications` | メールごとの確認コードとセッションのハッシュ、有効期限、使用日時、送信・入力回数。 |
| `mall_email_send_limits` | 送信元 IP のハッシュと時間枠内の送信回数。 |

注文は会員にひもづき、注文 ID で商品明細、模擬決済、ポイント履歴をたどれます。Oracle の定義では、会員別の注文・ポイント履歴、注文別の商品明細、商品別レビューの参照にインデックスを用意しています。 [Oracle スキーマ定義](src/main/resources/db/schema-oracle.sql)

商品一覧は販売状態と ID・カテゴリー・価格の複合索引を利用できる構成です。検索用 CLOB を一覧の取得列から外し、先頭ページが24件未満なら総件数の取得を省略します。部分一致には引き続き `INSTR` を使います。
Oracle のデータを確認する場合は、SQL Developer で `mall` ユーザーに接続して次の参照クエリを実行します。

```sql
SELECT id, name, price, stock, active FROM mall_products ORDER BY id;
SELECT product_id, reason, before_qty, after_qty,
       after_qty - before_qty AS change_qty, created_at
FROM mall_stock_log ORDER BY id DESC FETCH FIRST 50 ROWS ONLY;
SELECT id, member_id, status, shipping_status, subtotal, coupon_discount, points_used, amount_paid
FROM mall_orders ORDER BY id DESC;
SELECT order_id, kind, amount, balance_after
FROM mall_point_ledger ORDER BY id DESC;
```

## 実装済みの機能

管理者は「商品」で初期在庫を登録し、登録後は[「在庫管理」タブ](https://github.com/doumybest/shopping_mall_toy_project_front#在庫管理)で入出庫を記録します。旧画面から商品更新時に在庫数を送ると HTTP 400 になるため、フロントエンドも併せて更新してください。

手動の入庫（`RECEIPT`）と出庫（`RELEASE`）では `order_id` は NULL です。注文時の販売（`SALE`）と区別できます。各プロシージャは `SELECT ... FOR UPDATE` で対象行をロックし、在庫の更新と履歴の追加を同じトランザクションで実行します。確定とロールバックは Spring が担当します。H2 デモでは Java で同じ処理を行います。

| 機能 | 実装内容 |
| --- | --- |
| メール認証と会員登録 | SMTP で6桁の確認コードを送信します。コードは5分間有効で、再送間隔は60秒、送信上限は1時間にメールアドレスあたり5回、送信元 IP あたり20回です。コード入力は送信ごとに最大5回です。確認後10分以内に、同じメールアドレスとブラウザーセッションで1回登録できます。 |
| ログインと権限管理 | パスワードは BCrypt でハッシュ化します。セッションログイン、ログアウト、ログイン中の会員情報取得、CSRF 対策、一般会員と管理者のアクセス制御を実装しています。セッションはサーバーのメモリに保持されるため、再起動後は再ログインが必要です。 |
| 検索・ページングと同時購入推薦 | 公開商品を商品名・説明、カテゴリー、価格範囲、在庫で絞り込み、24件単位で取得します。検索は全角・半角を正規化します。商品詳細では同じ注文で購入された販売中・在庫ありの商品を最大5件返します。 |
| 商品閲覧と管理 | 販売中の商品を一覧・詳細で公開します。管理者は商品を登録し、価格や説明を変更し、販売を停止できます。販売停止時は `active=0` にして商品レコードを保持します。 |
| オプション | 管理者が代表商品または既存のオプションを指定して独立した商品を登録します。価格、在庫、レビュー、注文は商品 ID ごとに管理します。 |
| 閲覧履歴・関連商品 | ブラウザーが保持する直近12件の ID から販売中の商品を指定順に返します。同時購入の候補が5件未満なら、画面側が同じカテゴリーの候補で補います。 |
| 配送先 | ログインした会員は自分の配送先を登録・編集・削除し、既定の配送先を選べます。郵便番号検索では町域までの候補を返します。 |
| 入庫登録 | `mall_receive_stock` が販売中の商品の現在庫に加算します。入庫後に100万個を超える場合は ORA-20002（HTTP 409）を返します。 |
| 手動出庫 | `mall_release_stock` が販売中の商品の現在庫から減算します。在庫不足なら ORA-20004（HTTP 409）を返します。注文・売上・配送に影響しません。 |
| 入出庫管理 | `ProductService.changeStock` が販売・取消・返品の変更と履歴を同じトランザクションで処理します。登録時も初期数量を記録します。管理画面は商品一覧から残り5個以下を抽出します。 |
| カートとお気に入り | 会員ごとに DB に保存します。カートでは商品を追加し、商品ごとの数量を指定し、削除できます。お気に入りは一覧、追加、解除に対応します。 |
| 注文と模擬決済 | 受取人・電話番号・配送先を入力し、カート全体を注文します。送料は無料です。決済時点の価格と在庫をサーバーで確認し、`MOCK_CARD` または `MOCK_PAY` で模擬決済を記録します。注文時の商品名と単価を明細に保存します。 |
| 二重注文と在庫の保護 | 同じ会員が同じ `requestKey` と注文内容で再送すると、既存の注文を返します。同じキーで内容が異なる場合は HTTP 409 を返します。会員と商品に行ロックをかけ、在庫更新、決済記録、注文保存、ポイント更新、カートの消去を同一トランザクションで実行します。 |
| 同時購入 | 会員行をロックした後、商品 ID の昇順で `PESSIMISTIC_WRITE` を取得します。各オプションの販売状態と最新在庫を再確認し、不足時は HTTP 409 で注文を中止します。 |
| ポイント | 金額は整数の日本円（JPY）で、1ポイントは1円です。利用上限は利用できる正の残高とクーポン割引後の商品合計の小さい方です。クーポンとポイント適用後の模擬決済額の1%を、小数点以下切り捨てで付与します。利用・付与・取消時の精算は履歴に記録します。 |
| 注文履歴と全体取消 | 会員は自分の注文一覧と明細を参照できます。発送前に注文全体を取り消すと、在庫を戻し、模擬返金を記録し、利用ポイントを返還して付与ポイントを取り消します。付与ポイントをすでに使っている場合、残高がマイナスになることがあります。以後の付与で相殺され、正の残高を利用できます。 |
| 明細ごとの返品 | 会員は自分の配達完了注文の明細を全数量単位で1回申請できます。管理者は承認・却下を行い、承認時に模擬返金、在庫復元、ポイント精算を同一トランザクションで実行します。承認の再送は二重反映を防ぎます。 |
| カスタマーサポート | FAQ は公開です。会員は自分の相談を作成・閲覧し、管理者が受信箱から返信します。最後の発言が会員側の相談には返信待ちの状態を返します。 |
| 会員管理 | 管理者は氏名・メールで会員を検索し、購入履歴の確認と購入制限の設定・解除ができます。制限中の会員は新規注文が HTTP 403 となり、過去の注文履歴とサポートは利用できます。 |
| 管理者売上 | 日別の注文件数・決済額・取消と返品の返金額、販売数上位5商品、直前の同じ日数の純売上を返します。返金は処理日に計上します。 |
| 共有デモデータ | `demo,demo-data` で H2 に会員100人、15カテゴリーの商品210点、注文300件を初回投入します。注文日時は初回起動日を基準にし、データはファイル DB に保存します。 |
| 配送ステータス | 管理者が `PREPARING`（発送準備中）→ `SHIPPED`（発送済み）→ `DELIVERED`（配達完了）の順に更新します。会員は自分の注文履歴と詳細で確認できます。 |
| イベントとクーポン | 管理者が掲載期間（JST）と公開設定を管理します。開催中の公開イベントは誰でも閲覧でき、会員はイベントごとに1回クーポンを受け取れます。注文につき1枚を適用でき、割引上限は商品合計です。発送前に注文を取り消すと、イベント終了前であればクーポンを再利用できます。 |
| 先着発行 | 会員ごとの重複を確認し、イベント行を `SELECT FOR UPDATE` でロックして発行数を確認します。ロック取得順に処理し、上限に達すると HTTP 409 を返します。使用や注文取消で発行枠は戻りません。 |
| 商品レビュー | レビュー一覧は公開されます。購入済みの商品に、会員1人につき1件のレビューを投稿できます。評価は1〜5、本文は1,000文字以内です。投稿者は自分のレビューを削除でき、投稿後に注文を取り消しても既存のレビューは残ります。 |
| 日本語と稼働確認 | 初期商品、入力検証メッセージ、API の代表的なエラー応答を日本語で提供します。`/api/health` でアプリの稼働状態と模擬決済モードを確認できます。 |

## 主な API

| メソッド | パス | 用途 |
| --- | --- | --- |
| GET | `/api/health`、`/api/auth/csrf` | 稼働確認と CSRF トークンの取得 |
| POST | `/api/auth/email/send`、`/api/auth/email/verify`、`/api/auth/register` | 確認コード送信・照合・会員登録 |
| POST | `/api/auth/login`、`/api/auth/logout` | セッションの開始と終了 |
| GET | `/api/support/faq` | 公開 FAQ。質問 `question` と回答 `answer` の配列 |
| GET / POST | `/api/support/threads` | 本人の相談一覧（最新発言順、0 始まりの `page`、30 件）。作成時は `kind`（`INQUIRY` または `CHAT`）、`subject`（120 文字以内）、`message`（2,000 文字以内）を送り、201 と相談情報を受け取ります。 |
| GET / POST | `/api/support/threads/{id}/messages` | 本人の相談の発言一覧・返信。`after` より大きい ID の発言を昇順に最大 100 件返します。返信は `message` を送り、成功時は 204 です。 |
| GET | `/api/admin/support/threads` | 管理者の受信箱。最新発言順に 30 件、`awaitingReply` は会員側の発言が最後なら true。 |
| GET / POST | `/api/admin/support/threads/{id}/messages` | 管理者による発言の取得・返信。会員側と同じカーソル・本文形式を使います。 |
| GET | `/api/admin/members`、`/api/admin/members/{id}/orders` | 管理者による会員検索（`search`、`blockedOnly`）と購入履歴。どちらも `page` で 30 件ずつ取得します。購入履歴は注文番号・状態・日時・支払額・商品明細を返します。 |
| PUT | `/api/admin/members/{id}/blacklist` | 管理者が `blocked` で購入制限を設定・解除します。設定時は `reason`（300 文字以内）が必須です。管理者アカウントは変更対象外です。成功時は 204 です。 |
| GET | `/api/cart/count` | ログイン中の会員のカート内の商品数量合計 |
| GET | `/api/auth/me` | ログイン中の会員情報 |
| GET | `/api/products`、`/api/products/{id}` | 商品一覧と詳細 |
| GET | `/api/products/categories`、`/api/products/{id}/related` | 販売中の商品カテゴリー、同時購入された在庫のある商品（最大5件） |
| GET | `/api/products/{id}/options`、`/api/products/{id}/similar` | 公開。販売中の同一グループ、または同じグループを除いた同一カテゴリーの在庫あり商品を価格差の小さい順に最大10件 |
| GET | `/api/products/recent?ids=3,1,2` | 公開。最大12件の ID を受け、販売中の商品を指定順で返します |
| GET / POST | `/api/addresses` | 本人の一覧取得・保存。`recipient`、`phone`、`address`、`preferred` を送信。`id` 付きで更新 |
| DELETE | `/api/addresses/{id}` | 本人の配送先を削除。他会員の ID は更新・削除ともに 404 |
| GET | `/api/addresses/postal/{code}` | ログイン必須。数字7桁に対する住所文字列の配列。該当なしは空配列、外部通信失敗は 502 |
| POST | `/api/admin/products/{id}/receipts` | 管理者専用。例 `{"quantity":5}` → `{"previous":2,"quantity":5,"next":7}`。1～100万の整数以外は400、対象外は404、加算後100万超は409。再送すると再加算されます。 |
| POST | `/api/admin/products/{id}/releases` | 管理者専用。例 `{"quantity":4}` → `{"previous":7,"quantity":4,"next":3}`。1～100万の整数以外は400、対象外は404、在庫不足は409。再送すると再度減算されます。 |
| GET | `/api/admin/stock-log` | 管理者専用。`productId` で絞り込み、`before` 未満の履歴 ID を降順に最大50件返します |
| GET | `/api/products/catalog` | `search`、`category`、`min`、`max`、`inStock`、`sort`（`latest`・`low`・`high`）、`page`（0始まり）で検索。全件数と最大24件を返します |
| POST / PUT / DELETE | `/api/admin/products`（POST）、`/api/admin/products/{id}`（PUT・DELETE） | 管理者による商品登録・更新・販売停止。初期在庫は登録時だけ指定できます。PUT では `stock` を省略し、`originalStock` は不要です。在庫数を送信すると HTTP 400 を返します。 |
| POST | `/api/admin/products?variantOf=101` | 管理者専用。通常の商品登録と同じ本文で、指定商品と異なる名前のオプションを作成します |
| GET / PUT / DELETE | `/api/cart`（GET・PUT）、`/api/cart/{productId}`（DELETE） | 自分のカートの参照・数量設定・削除 |
| GET / PUT / DELETE | `/api/wishlist`（GET）、`/api/wishlist/{productId}`（PUT・DELETE） | 自分のお気に入りの参照・追加・解除 |
| GET | `/api/orders`、`/api/orders/{orderId}`、`/api/points` | 自分の注文一覧・注文詳細・ポイント履歴。注文一覧とポイント履歴は `page`（0 始まり、既定 0）で各 30 件を取得します。 |
| POST | `/api/orders/checkout`、`/api/orders/{orderId}/cancel` | 注文確定と発送前の全体取消。注文確定には確認済みの `confirmation.items`（各商品の `productId`、`unitPrice`、`quantity`）と `confirmation.discount`（適用するクーポン割引額、割引なしは 0）が必要です。クーポンを使う場合は `couponEventId` も指定します。 |
| GET | `/api/events` | 開催中の公開バナー。詳細と同様に上限 `issueLimit` と発行済み枚数 `issued` を含みます |
| GET | `/api/events/{id}`、`/api/events/{id}/image` | 開催中の公開イベントの詳細と画像。未公開・期間外のイベントは `404` |
| POST | `/api/events/{id}/coupon` | 会員のみ。受取済み・配布終了時は HTTP 409 |
| GET | `/api/coupons` | ログイン中の会員が利用できるクーポン一覧 |
| GET | `/api/coupons/claimed-events` | 利用済みを含む、ログイン中の会員が受け取ったイベント ID の一覧 |
| GET / POST / PUT / DELETE | `/api/admin/events`（GET・POST）、`/api/admin/events/{id}`（PUT・DELETE） | 管理者によるイベント一覧・登録・更新。`imageData` に JPEG・PNG・WebP のデータ URL を指定できます（512 KB まで）。未指定は画像を維持し、空文字で画像を取り除きます。削除すると一覧と公開ページから消え、発行済みのクーポンと注文履歴は保持されます |
| POST / PUT | `/api/admin/events`、`/api/admin/events/{id}` | `issueLimit` は 0〜1,000,000。発行済み枚数より少ない正の上限は設定できません |
| GET | `/api/returns` | 自分の返品申請一覧 |
| POST | `/api/orders/{orderId}/returns` | 配達済みの注文明細を `productId` と `reason` で返品申請 |
| GET | `/api/admin/returns` | `status`（既定は `REQUESTED`）と `page`（0始まり、30件）で返品申請を取得 |
| PUT | `/api/admin/returns/{itemId}` | JSON の `approved`（真偽値）で返品を承認・却下 |
| GET | `/api/admin/sales` | `days`（1〜90、既定30）の日別集計 `days`、販売数上位5商品 `topProducts`、直前の同期間の純売上 `previousNet` |
| GET | `/api/admin/orders?page=0` | 管理者向けの配送管理一覧。1ページ30件。ページ番号は0から始まります |
| PUT | `/api/admin/orders/{orderId}/shipping` | 管理者による配送ステータス更新。JSON の `shippingStatus` を指定します |
| GET / POST / DELETE | `/api/products/{productId}/reviews`（GET・POST）、`/api/reviews/{reviewId}`（DELETE） | レビューの閲覧・投稿・削除 |

API を直接呼び出す場合は、`GET /api/auth/csrf` が返す `headerName` と `token` を変更リクエストのヘッダーに設定し、同じセッションの Cookie を送信します。ログインは `application/x-www-form-urlencoded` で `email` と `password` を送信します。会員登録や注文など、リクエスト本文を受け取る他の API では JSON を使用します。ログインやログアウト後は CSRF トークンを取得し直します。

## テストと現在の提供範囲

単体テストは JUnit・AssertJ・Mockito で実装します。テスト名の `@DisplayName` に日本語で正常系・異常系・境界値を示し、メソッド内は「前提・操作・期待結果」の順に記述します。Spring Boot や DB の起動なしで単体テストのみを実行できます。

```powershell
mvn "-Dtest=*UnitTest,ProductServiceTest" test
```

| 対象 | 単体テストクラス |
| --- | --- |
| メール認証・会員登録 | `AuthenticationUnitTest` |
| 商品更新時の在庫維持・在庫指定の拒否、商品検索・ページング・同時購入推薦 | `ProductServiceTest`、`CatalogControllerUnitTest` |
| カート・お気に入り・レビュー | `CartReviewUnitTest` |
| イベント・画像・クーポン | `EventUnitTest` |
| 注文・模擬決済・在庫・ポイント・配送 | `OrderServiceUnitTest` |
| 管理者売上・返品 | `SalesReturnControllerUnitTest` |
| デモデータ生成・再投入防止 | `DemoDatasetUnitTest` |

`ShoppingMallIntegrationTest` では商品検索の正規化・境界値、推薦・売上への反映、返品の累計精算上限、同時承認、在庫保存失敗時のロールバックを確認します。同じクラスで、他会員の相談へのアクセス拒否、管理者の返信、返信待ち順の更新、購入制限と解除、商品編集からの在庫変更拒否、注文確認後の価格変更も検証します。対象クラスだけを実行する場合は `mvn "-Dtest=ShoppingMallIntegrationTest" test` を使用します。SQL の実行結果、認可・CSRF、並行処理や実トランザクションのロールバックは結合テストで確認します。

追加の検証項目は、残り1枚を2会員が同時に取得した場合の成功1件と HTTP 409 が1件、オプション購入時の独立した在庫と取消履歴、別会員による配送先の閲覧・削除防止です。`OrderServiceUnitTest` では在庫変更処理をモックし、注文・取消後の数量を検証します。

`mvn test` では、H2 の Oracle 互換モードを使い、会員権限と CSRF、メール認証、二重注文、同時注文時の在庫、トランザクションのロールバック、ポイント精算、レビュー権限、公開バナーの取得、クーポンの受取と注文への適用、配送ステータスの更新などを確認します。メール送信のテストはローカル SMTP サーバーを使用します。実際の Oracle への接続や Gmail での受信は、それぞれの環境で別途確認してください。

入出庫の結合テストだけを実行する場合は、バックエンド直下で次のコマンドを使います。既定の接続先は H2 です。

```powershell
mvn "-Dtest=ShoppingMallIntegrationTest#receipt*+release*" test
```

Oracle で検証する場合は、初期スキーマを適用した専用テストユーザーを用意します。テスト用プロセスで `SPRING_DATASOURCE_URL`、`SPRING_DATASOURCE_USERNAME`、`SPRING_DATASOURCE_PASSWORD` をその接続先に設定し、`SPRING_DATASOURCE_DRIVER_CLASS_NAME=oracle.jdbc.OracleDriver`、`SPRING_SQL_INIT_MODE=never` を指定します。

V12・V13 の入出庫は H2 と Oracle の専用テストスキーマで権限・数量境界・同時入庫・残り1個の同時出庫・履歴保存失敗時のロールバックを検証します（`ShoppingMallIntegrationTest#receipt*+release*`）。テストで一時的な制約を作成するため、業務 DB では実行しないでください。サーバーから ZipCloud への実通信、大規模データでの検索性能は別途検証が必要です。

現行版はローカル学習用の MVP です。パスワード再設定、ログイン試行回数の制限、配送業者との連携、注文の一部取消、商品画像のアップロード、外部決済の承認・Webhook・返金照合は未実装です。公開環境に配置する場合は、HTTPS、`COOKIE_SECURE=true`、同一オリジンの `/api` プロキシ、データベースや SMTP の認証情報の管理が必要です。
