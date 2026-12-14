# Rota Cultural — Backend (`rc-service`)

API REST do projeto **Rota Cultural**, desenvolvida em **Java 25**, **Spring Boot 4.1.1**, **Spring Security**, **JWT (Nimbus OAuth2 Resource Server)**, **Spring Data JPA** e **MySQL 8.0**.

---

## Sumário

1. [Arquitetura e Tecnologias](#arquitetura-e-tecnologias)
2. [Pré-requisitos](#pré-requisitos)
3. [Configuração de Ambiente e Segurança](#configuração-de-ambiente-e-segurança)
4. [Banco de Dados, Migrations e Seed Inicial](#banco-de-dados-migrations-e-seed-inicial)
5. [Storage de Imagens (Local e Produção / Azure Blob)](#storage-de-imagens-local-e-produção--azure-blob)
6. [Catálogo automático](#catálogo-automático)
7. [Como Executar Localmente](#como-executar-localmente)
8. [Testes Automatizados](#testes-automatizados)
9. [Docker](#docker)
10. [Papéis (Roles) e Regras de Autorização](#papéis-roles-e-regras-de-autorização)
11. [Principais Endpoints da API](#principais-endpoints-da-api)
12. [Status do MVP](#status-do-mvp)

---

## Arquitetura e Tecnologias

- **Linguagem / Runtime:** Java 25 (`eclipse-temurin:25`)
- **Framework:** Spring Boot `4.1.1`
- **Persistência:** Spring Data JPA / Hibernate + MySQL (`mysql-connector-j`)
- **Segurança:** Spring Security + `spring-boot-starter-security-oauth2-resource-server` (JWT HS256 assinado/validado com Nimbus `JwtEncoder` / `JwtDecoder`) + `BCryptPasswordEncoder`
- **Validação & Docs:** Jakarta Bean Validation + SpringDoc OpenAPI UI (`3.1.1` em `/swagger-ui.html`)
- **Storage:** Abstração `StorageService` com implementação local `FileSystemStorageService` (`multipart/form-data`)

---

## Pré-requisitos

- **JDK 25** configurado em `JAVA_HOME` (ou utilizado pelo Maven Wrapper `mvnw`/`mvnw.cmd`)
- **MySQL 8.0+** em execução na porta `3306`
- **Docker** (opcional, para build/execução em container)

---

## Configuração de Ambiente e Segurança

1. Copie `.env.example` para `.env` na raiz de `rc-service`:

```bash
cp .env.example .env
```

2. Preencha as variáveis conforme seu ambiente (**nunca versione `.env` nem chaves reais no Git**):

| Variável | Descrição | Valor padrão (`dev`) / Produção (`prod`) |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | Profile Spring ativo | `dev` (padrão local) / `prod` (obrigatório na Azure) |
| `DB_URL` | URL JDBC do MySQL 8.0 | Local `jdbc:mysql://localhost:3306/rotacultural...` / Obrigatório em `prod` |
| `DB_USERNAME` | Usuário do MySQL | Obrigatório em `prod` |
| `DB_PASSWORD` | Senha do MySQL | Obrigatório em `prod` |
| `JWT_SECRET_BASE64` | Segredo HMAC SHA-256 em Base64 (>= 256 bits) | Fallback **apenas em `dev`/`test`**; rejeitado em `prod` se vazio ou padrão |
| `CORS_ALLOWED_ORIGINS` | Origens permitidas no CORS (separadas por vírgula) | `http://localhost:5173,...` / URL HTTPS da Vercel em `prod` |
| `APP_STORAGE_PROVIDER` | Provedor de mídia (`local` ou `azure`) | `local` em `dev` / `azure` em `prod` |
| `UPLOAD_DIR` | Diretório físico para uploads locais | `./uploads` |
| `AZURE_STORAGE_ACCOUNT_NAME` | Nome da Storage Account no Azure | Obrigatório quando `APP_STORAGE_PROVIDER=azure` |
| `AZURE_STORAGE_CONTAINER_NAME` | Container privado do Blob | `places-media` |
| `APP_BOOTSTRAP_ADMIN_EMAIL` / `PASSWORD` | Opcional para criar ADMIN inicial em `prod` | Vazio por padrão (nunca semeia contas demo em `prod`) |
| `APP_SEED_DEMO_PASSWORD` | Senha das contas demo locais (somente `dev`) | Vazio por padrão: sem ela, nenhuma conta demo é criada; nunca usada em `prod` |

### Autenticação JWT (`JwtConfig`, `AuthService`, `AuthController`)

- `POST /auth/login` valida e-mail e senha via `PasswordEncoder` (BCrypt) e emite JWT HS256 com:
  - emissor (`iss`): `rc-service`
  - expiração (`exp`): `86400` segundos (24h)
  - claims: `sub` (ID do usuário), `userId`, `email`, `name`, `role`
  - permissões consultam o perfil atual no banco; rebaixamento/exclusão tem efeito imediato.
- `JwtConfig` rejeita em `prod` qualquer chave vazia ou igual ao segredo padrão de desenvolvimento.
- `GET /auth/me` e todos os endpoints protegidos recuperam o usuário autenticado exclusivamente a partir do token validado pelo `JwtDecoder` — nenhum `userId` enviado no corpo da requisição redefine propriedade de dados.

---

## Banco de Dados, Migrations e Seed Inicial

- Scripts SQL compatíveis com **MySQL 8.0**:
  - `src/main/resources/db/migration/V1__baseline_schema.sql`
  - `src/main/resources/db/migration/V2__mvp_evolution.sql`
  - `src/main/resources/db/migration/V3__trip_plan_and_reports.sql`
  - `src/main/resources/db/migration/V4__catalog_import.sql`
- **Desenvolvimento (`dev`):** usa `application-dev.properties` (`ddl-auto=update`), seed idempotente de categorias, 3 usuários demo (`admin@rotacultural.com`, `nativo@rotacultural.com`, `usuario@rotacultural.com` com senha definida localmente em `APP_SEED_DEMO_PASSWORD` (sem a variável, as contas demo não são criadas)), 15 locais (`12` `APROVADO`, `2` `EM_AVALIACAO`, `1` `REJEITADO`) e avaliações iniciais.
- **Produção (`prod`):** Flyway registra V1 a V4 uma única vez, valida checksums e interrompe startup em erro. Usa `ddl-auto=validate`, SQL init desativado e nenhum baseline/clean automático. `ProductionSafetyConfig` rejeita filesystem, seed demo, DDL automático e JDBC sem `sslMode=VERIFY_IDENTITY`.
- Antes do primeiro deploy, aplicar migrações com `deploy/DatabaseSetup.java migrate` e credenciais administrativas apenas no ambiente do processo. O mesmo utilitário (`provision-user`) cria `rc_app` com SELECT/INSERT/UPDATE/DELETE no schema; não redefine senha existente. Schema preexistente sem histórico exige auditoria e adoção manual, nunca baseline automático.

---

## Storage de Imagens (Local e Azure Blob Storage)

- Upload via `POST /places/{id}/images` (`multipart/form-data`, campo `files`, parâmetro opcional `cover=true|false`). O local pode ter até cinco fotos no total. `ImageFileValidator` valida os arquivos:
  - limite de `5 MB` por arquivo (`25 MB` por requisição);
  - formatos aceitos: `.jpg`, `.jpeg`, `.png`, `.webp` validados por extensão, `Content-Type` e assinatura binária (magic bytes);
  - rollback automático em falha parcial no lote para evitar arquivos órfãos;
  - apenas chave canônica `/uploads/places/{id}/{uuid}.{ext}` e metadados vão ao MySQL (sem Base64 nem URLs SAS expiradas gravadas no banco).
- Envie pelo menos uma foto antes de aprovar o local. O cadastro com status `APROVADO` inicia em `EM_AVALIACAO`. Para excluir a última foto, envie uma substituta primeiro.
- O dono ou `ADMIN` pode definir a capa em `PATCH /places/{placeId}/images/{imageId}/cover`. A resposta lista as fotos com a nova capa em primeiro lugar.
- Provedores sob a interface `StorageService`:
  - **`FileSystemStorageService` (`app.storage.provider=local`):** padrão em `dev`/`test`, gravando em `UPLOAD_DIR`.
  - **`AzureBlobStorageService` (`app.storage.provider=azure`):** padrão em `prod`, utilizando o SDK oficial `com.azure:azure-storage-blob` + `DefaultAzureCredential` (Managed Identity na Azure) em container **privado** (`places-media`).
- **Controle de acesso na leitura (`MediaController`):**
  - fotos de locais `APROVADO` são servidas publicamente via `GET /uploads/places/{placeId}/{filename}`;
  - fotos de locais `EM_AVALIACAO` ou `REJEITADO` exigem assinatura HMAC temporária na resposta da API ou autenticação do criador/`ADMIN` (`403 Forbidden` para anônimos sem assinatura).

---

## Catálogo automático

O importador usa Wikidata, Wikipédia em português, Wikimedia Commons e OpenStreetMap. Os locais e as fotos trazem os créditos e as licenças nas respostas da API. As fotos do Commons são servidas pela Wikimedia.

Restaurantes, cafés e hospedagens vêm do OpenStreetMap (uma consulta Overpass por cidade, só na sincronização semanal). Por cidade entram até 25 locais de gastronomia e 12 de hospedagem com nome, coordenadas e o cadastro mais completo (site, telefone, horário, endereço, cozinha, estrelas). Eles ficam públicos (`APROVADO`) sem foto e sem preço, com `source=openstreetmap`, `external_id=node/123` e licença ODbL. Duplicatas são detectadas pelo ID OSM, pela tag `wikidata` e por mesmo nome e categoria a até 150 m. Locais com `sync_locked` nunca são sobrescritos e nada é apagado.

| Variável de ambiente | Uso |
| --- | --- |
| `CATALOG_SYNC_TOKEN` | Credencial opcional para `X-Catalog-Sync-Token`, com pelo menos 32 caracteres. Vazio desativa essa forma de acesso. JWT de ADMIN também dá acesso. |
| `CATALOG_USER_AGENT` | Defina um identificador com contato, como um e-mail da operação. A Wikimedia pode responder com HTTP 429 e pedir uma espera de cerca de 50 segundos se faltar contato. |
| `CATALOG_MAX_PER_CITY` | Quantidade máxima de candidatos por cidade. Padrão `30`. |
| `CATALOG_IMPORT_WITHOUT_PHOTO` | Padrão `false`. Com `true`, novos locais sem foto válida entram como `EM_AVALIACAO`. |
| `CATALOG_OSM_ENRICHMENT` | Usa o Overpass para complementar endereço, horário e outros campos. Padrão `true`. |
| `CATALOG_OSM_POIS` | Importa gastronomia e hospedagem do OpenStreetMap. Padrão `true`. |
| `CATALOG_OVERPASS_FALLBACK_URL` | Segunda instância Overpass, usada quando a principal falha. Vazio desativa. |

As demais propriedades `catalog.*` estão em `application.properties`. O limite `catalog.max-api-calls-per-run` inclui retentativas e, quando esgotado, pausa no checkpoint da cidade. Aumente o limite para retomar a mesma execução.

Use `POST /catalog/sync/runs?dryRun=true` para simular ou `dryRun=false` para importar. Processe uma cidade por chamada a `POST /catalog/sync/runs/{id}/step` até `done: true`. Consulte o histórico em `GET /catalog/sync/runs` e o relatório em `GET /catalog/sync/runs/{id}`. Ao retomar, confira o `dryRun` da execução retornada. Com o token, `trigger=SCHEDULE` ou `trigger=MANUAL` (padrão) fica gravado em `triggerSource`; com JWT de ADMIN o valor é sempre `ADMIN`. `GET /catalog/sync/status` devolve `lastRun`, `lastScheduledRun`, `nextScheduledRunAt` (ISO-8601 com `-03:00`) e `schedule`.

```sh
java -jar target/rc-service-0.0.1-SNAPSHOT.jar --spring.main.web-application-type=none --catalog.import.run=true --catalog.import.dry-run=true --catalog.import.cities=Salvador,Paraty
```

No GitHub Actions, defina as variáveis `ENABLE_CATALOG_SYNC=true` e `CATALOG_API_URL`, além do secret `CATALOG_SYNC_TOKEN` com o mesmo valor do backend. O agendamento importa aos domingos às 03:00 de Brasília (`0 6 * * 0` em UTC; mantenha `catalog.schedule-cron` igual). **O agendamento do GitHub Actions é melhor esforço e pode atrasar horas** (o run de 13/12/2026 começou cerca de 15 h depois); isso não é erro da API. A lógica fica em `.github/scripts/catalog-sync.sh`: aquece a API em `/health` (cold start de ~40-60 s), repete 409/429/500/502/503/504/timeout com espera crescente e `Retry-After`, consulta `GET /catalog/sync/runs/{id}` depois de um timeout do ingress (240 s) em vez de repetir o passo às cegas, encerra na hora em 401/403 e retoma pelo checkpoint. O token nunca é impresso. Ao fim grava o Job Summary (status final, execução, cidades, falhas, fontes afetadas, criados/atualizados/preservados, retentativas e próxima ação).

**Contrato de conclusão.** `state` na resposta de cada execução: `COMPLETED` (sem erros), `COMPLETED_WITH_ERRORS` (terminou, mas alguma fonte externa falhou), `RUNNING`, `INTERRUPTED` (lease vencido no meio de um passo; o próximo `step`/`start` retoma), `PAUSED_BUDGET` (limite de chamadas externas) e `FAILED` (reservado). `pending` lista cidade + fontes (`WIKIDATA`, `OSM`) que falharam e `summary` traz cidades com falha, fontes afetadas e retentativas. Erro de autenticação, banco ou integridade nunca vira sucesso: o passo é desfeito (HTTP 5xx), o lease é devolvido e a execução continua retomável. O workflow só termina com exit 0 em `COMPLETED`; com `COMPLETED_WITH_ERRORS` ele faz até 3 rodadas de recuperação e, se ainda restarem pendências, falha com instruções.

**Recuperação direcionada.** `POST /catalog/sync/recovery` (token ou ADMIN) cria uma execução `RECOVERY` só com as cidades/fontes pendentes das execuções recentes (`GET /catalog/sync/status` mostra `pending` e `recoverable`), sem reiniciar todas as cidades e com a mesma deduplicação. Responde 201 (nova), 200 (retoma a execução em aberto), 204 (nada pendente) ou 409 com `Retry-After` (passo em andamento). As pendências ficam no `report` com o marcador `{rc:fontes=...;pendentes=...;retentativas=N}`; linhas antigas (`— erro:` e `| OSM — erro:`) também são entendidas, sem migração de banco. No GitHub, rode o workflow manualmente com `mode = recover`.

**Provedores.** Cada passo tem um prazo (`catalog.step-deadline-seconds`, padrão 150 s) para responder antes do ingress; o que não coube fica como fonte pendente. 429/503 respeitam `Retry-After` (acima de 90 s a fonte fica pendente); 4xx permanente não é repetido; consulta que estourou o tempo não é repetida igual: o Wikidata divide por categoria e depois por classe, e o Overpass alterna entre `catalog.overpass-url` e `catalog.overpass-fallback-url` em até 2 rodadas. Toda tentativa conta em `catalog.max-api-calls-per-run`. Respostas 409 trazem `Retry-After` (5 a 60 s).

---

## Como Executar Localmente

No PowerShell (Windows), carregando as variáveis do `.env` e garantindo JDK 25:

```powershell
cd rc-service
Get-Content .env | ForEach-Object {
  $line = $_.Trim()
  if ($line -and -not $line.StartsWith("#")) {
    $k, $v = $line.Split("=", 2)
    [Environment]::SetEnvironmentVariable($k.Trim(), $v.Trim(), "Process")
  }
}
.\mvnw.cmd spring-boot:run
```

Ou empacotando e executando o JAR:

```powershell
.\mvnw.cmd -DskipTests package
java -jar target\rc-service-0.0.1-SNAPSHOT.jar
```

A API sobe em `http://localhost:8081` e a documentação OpenAPI fica disponível em `http://localhost:8081/swagger-ui.html`.

---

## Testes Automatizados

O perfil de teste (`src/test/resources/application-test.properties`) utiliza um schema MySQL isolado (`rotacultural_test` com `ddl-auto=create-drop`) para não interferir no banco de desenvolvimento.

```powershell
cd rc-service
.\mvnw.cmd test
```

Suites incluídas (`12` testes ao todo):
- `RcServiceApplicationTests`: carregamento do contexto Spring Boot + JPA + Security.
- `MigrationIntegrationTests`: MySQL em `rotacultural_migration_test`, V1/V2, validação Hibernate e reexecução sem perda de dados; `UploadSafetyTests` e `ProductionSafetyTests`: falhas de upload e configuração insegura.
- `MvpIntegrationTests`: cadastro com bloqueio de `ADMIN`/solicitação segura de `NATIVO`, login JWT e expiração, hierarquia e checagem de propriedade entre usuários, ciclo completo de locais + imagens protegidas enquanto `EM_AVALIACAO` + rejeição + aprovação, regra de 30 dias em viagens + recomendações determinísticas + roteiros + favoritos + avaliações, e validações de `/health`, guardião de chave JWT em `prod` e `AzureBlobStorageService`.

---

## Docker

O `Dockerfile` usa build multi-stage (`eclipse-temurin:25-jdk` para compilar e `eclipse-temurin:25-jre-alpine` no runtime, com usuário não-root `app` e diretório `/app/uploads` com permissões adequadas):

```bash
cd rc-service
docker build -t rc-service:mvp .
docker run --rm -p 8081:8081 --env-file .env rc-service:mvp
```

*(Nota de ambiente: certifique-se de que o daemon Docker esteja em execução antes de executar os comandos acima.)*

---

## Papéis (Roles) e Regras de Autorização

Hierarquia configurada no `SecurityConfig`: **`ADMIN > NATIVO > USUARIO`** (+ acesso anônimo **`VISITANTE`**).

- **VISITANTE:** consulta locais `APROVADO`, categorias e prévia de recomendações (`POST /recommendations/preview`), realiza cadastro (`POST /user`) e login (`POST /auth/login`).
- **USUARIO:** herda visitante; gerencia seus dados (`PUT /user/{id}`), favoritos, avaliações (1 por local, editável), viagens (máx. 30 dias), preferências e roteiros gerados.
- **NATIVO:** herda usuário; cadastra locais (`POST /places` inicia sempre como `EM_AVALIACAO`), envia/remove imagens dos próprios locais e consulta seus envios (`GET /places/my`).
- **ADMIN:** herda nativo; gerencia usuários e aprova solicitações de `NATIVO` (`PATCH/PUT /user/{id}/role`), gerencia categorias e aprova/rejeita locais (`PATCH/PUT /places/{id}/status`).

---

## Principais Endpoints da API

| Domínio | Endpoints principais |
|---|---|
| **Health & Mídia** | `GET /health`, `GET /uploads/places/{placeId}/{filename}` |
| **Auth** | `POST /auth/login`, `GET /auth/me` |
| **Usuários** | `POST /user`, `GET /user` (ADMIN), `GET /user/{id}`, `PUT /user/{id}`, `PATCH/PUT /user/{id}/role` (ADMIN), `DELETE /user/{id}` |
| **Categorias** | `GET /categories`, `GET /categories/{id}`, `POST /categories` (ADMIN), `PUT /categories/{id}` (ADMIN), `DELETE /categories/{id}` (ADMIN) |
| **Locais** | `GET /places` (`q`, `city`, `state`, `catId`, `price`), `GET /places/paged`, `GET /places/{id}`, `GET /places/my` (NATIVO), `GET /places/admin` (ADMIN), `POST /places` (NATIVO), `PUT /places/{id}`, `PATCH/PUT /places/{id}/status` (ADMIN), `DELETE /places/{id}` |
| **Imagens** | `POST /places/{id}/images`, `GET /places/{id}/images`, `PATCH /places/{placeId}/images/{imageId}/cover`, `DELETE /places/{placeId}/images/{imageId}` |
| **Viagens & Pref.** | `POST /trip`, `GET /trip/me`, `GET /trip/{id}`, `PUT /trip/{id}`, `DELETE /trip/{id}`, `GET /preferences/trip/{tripId}`, `POST/PUT/DELETE /preferences` |
| **Recomendações** | `POST /recommendations/preview`, `GET /recommendations/trip/{tripId}` |
| **Roteiros** | `POST /itineraries/generate/{tripId}`, `GET /itineraries/trip/{tripId}`, `GET /itineraries/me`, `GET/PUT/DELETE /itineraries/{id}` |
| **Favoritos** | `POST /favorites`, `GET /favorites/me`, `DELETE /favorites/place/{locId}` |
| **Avaliações** | `GET /feedbacks/place/{locId}`, `POST /feedbacks`, `PUT /feedbacks/{id}`, `DELETE /feedbacks/{id}` |

### Planejamento de viagens, avaliações e denúncias

- `POST /trip` (201) e `PUT /trip/{id}` (200, dono ou ADMIN) aceitam os campos opcionais `state`, `groupType`, `pace`, `budgetProfile`, `stayType`, `stayOption`, `meals`, `foodPreferences`, `transports`, `costLodging`, `costFood`, `costTickets` e `costTransport`. As respostas de viagem incluem esses campos. Os quatro custos e `budget` são totais por pessoa para a viagem inteira.
- `GET /feedbacks/me` (USUARIO+, 200) lista as avaliações da própria conta, da mais recente à mais antiga.
- `POST /reports` (USUARIO+, 201) recebe `locId`, `reason` e `details` opcional. Local inexistente retorna 404, local sem aprovação retorna 400 e denúncia aberta duplicada retorna 409.
- `GET /reports/me` (USUARIO+, 200) lista as denúncias da própria conta. `GET /reports` (ADMIN, 200) lista a fila e aceita o filtro opcional `status` com `ABERTA`, `RESOLVIDA` ou `DESCARTADA`.
- `PATCH /reports/{id}` (ADMIN, 200) recebe `status` com `RESOLVIDA` ou `DESCARTADA` e `adminNote` opcional. A resposta inclui `dateResolved`.

---

## Status do MVP

- **Concluído no código:** Auth JWT/BCrypt, permissões e propriedade, perfis dev/prod seguros, Flyway V1 a V3 com validação de esquema, Blob privado/URLs assinadas, locais, planejamento de viagens, preferências, recomendações determinísticas, roteiros, favoritos, avaliações e denúncias.
- **Publicado:** Azure Students, `chilecentral`, imagem por digest e identidade `id-rc-service` atribuída pelo usuário (compatível com o ambiente Express). Scripts versionados em `deploy/`; estado e evidências em `docs/MVP_PROGRESS.md`.
