#!/usr/bin/env bash
# Sincronização do catálogo pelo GitHub Actions (chamada pelo workflow catalog-sync.yml).
#
# Contrato com a API (rc-service):
#   POST /catalog/sync/runs          cria ou retoma a execução (201/200)
#   POST /catalog/sync/runs/{id}/step  processa a próxima cidade (um passo = uma cidade)
#   POST /catalog/sync/recovery      cria/retoma uma execução só com as cidades e fontes PENDENTES (204 = nada pendente)
#   GET  /catalog/sync/runs/{id}     consulta o andamento (usado depois de timeout do ingress)
#   GET  /catalog/sync/status        pendências acumuladas (cidades + fontes WIKIDATA/OSM)
#
# Códigos de saída: 0 somente quando o status final é COMPLETED (inclusive depois de uma recuperação);
# 1 = execução incompleta ou com pendências (recuperável, ver "Próxima ação" no resumo); 2 = falha fatal
# (autenticação, HTTP inesperado, API fora do ar, resposta inválida).
#
# O token nunca é impresso: vai para o curl por um arquivo de cabeçalho temporário e o "set -x" fica desligado.
#
# Variáveis de ambiente (os atrasos existem para que os testes locais rodem em segundos):
#   CATALOG_API_URL, CATALOG_SYNC_TOKEN       obrigatórias
#   DRY_RUN=false  TRIGGER=MANUAL             MODE=full|recover (recover = só as pendências, sem execução completa)
#   WARMUP_ATTEMPTS=8 WARMUP_DELAY=15         cold start do Container App (~40-60 s + boot)
#   MAX_ATTEMPTS=9 BACKOFF_BASE=5 BACKOFF_MAX=90 RETRY_AFTER_MAX=120   retentativas por requisição
#   CURL_MAX_TIME=240 CONNECT_TIMEOUT=20      timeouts do curl (o ingress corta em 240 s)
#   STEP_PAUSE=3 MAX_STEPS=100 STALL_LIMIT=3  ritmo e limites do laço de passos
#   RECOVERY_ROUNDS=3 RECOVERY_WAIT=120       rodadas de recuperação direcionada e espera entre elas
#   POLL_ATTEMPTS=12                          consultas de GET /runs/{id} depois de um timeout
set +x
set -uo pipefail

API_URL="${CATALOG_API_URL:-}"
TOKEN="${CATALOG_SYNC_TOKEN:-}"
DRY_RUN="${DRY_RUN:-false}"
TRIGGER="${TRIGGER:-MANUAL}"
MODE="${MODE:-full}"
WARMUP_ATTEMPTS="${WARMUP_ATTEMPTS:-8}"
WARMUP_DELAY="${WARMUP_DELAY:-15}"
MAX_ATTEMPTS="${MAX_ATTEMPTS:-9}"
BACKOFF_BASE="${BACKOFF_BASE:-5}"
BACKOFF_MAX="${BACKOFF_MAX:-90}"
RETRY_AFTER_MAX="${RETRY_AFTER_MAX:-120}"
CURL_MAX_TIME="${CURL_MAX_TIME:-240}"
CONNECT_TIMEOUT="${CONNECT_TIMEOUT:-20}"
STEP_PAUSE="${STEP_PAUSE:-3}"
MAX_STEPS="${MAX_STEPS:-100}"
STALL_LIMIT="${STALL_LIMIT:-3}"
RECOVERY_ROUNDS="${RECOVERY_ROUNDS:-3}"
RECOVERY_WAIT="${RECOVERY_WAIT:-120}"
POLL_ATTEMPTS="${POLL_ATTEMPTS:-12}"
SUMMARY_FILE="${GITHUB_STEP_SUMMARY:-/dev/null}"

RETRIES=0            # retentativas feitas por este script
RECOVERY_DONE=0      # rodadas de recuperação executadas
FINAL_STATE=""       # estado final informado pela API (ou motivo da falha)
FINAL_ID=""
REASON=""            # explicação curta exibida no resumo
HTTP_CODE=""
RETRY_AFTER=""
WORK=""
LAST_RUN=""          # arquivo com o JSON da execução em andamento
NO_PENDING=false

log() { printf '%s\n' "$*"; }
fail() { printf '%s\n' "$*" >&2; }

if [[ -z $API_URL || -z $TOKEN ]]; then
  fail 'Defina CATALOG_API_URL e CATALOG_SYNC_TOKEN.'
  exit 2
fi
API_URL="${API_URL%/}"
WORK=$(mktemp -d)
printf 'X-Catalog-Sync-Token: %s\n' "$TOKEN" > "$WORK/auth.hdr"
chmod 600 "$WORK/auth.hdr" 2>/dev/null || true

summary() {
  {
    echo '## Catálogo automático'
    echo
    echo "- **Status final:** ${FINAL_STATE:-INDEFINIDO}${REASON:+ — $REASON}"
    echo "- **Modo:** $MODE · gatilho $TRIGGER · simulação: $DRY_RUN"
    echo "- **Retentativas deste script:** $RETRIES · rodadas de recuperação: $RECOVERY_DONE"
    shopt -s nullglob
    local files=("$WORK"/run-*.json)
    if ((${#files[@]})); then
      jq -rs '
        "- **Execuções:** " + (map("#\(.id) (\(.triggerSource), \(.state // .status))") | join(", ")),
        "- **Cidades processadas (soma):** \(map(.nextCityIndex) | add)/\(map(.totalCities) | add)",
        "- **Criados:** \(map(.createdCount) | add) · **atualizados:** \(map(.updatedCount) | add) · **preservados:** \(map(.unchangedCount + .lockedCount) | add) (inalterados + protegidos) · duplicados: \(map(.duplicateCount) | add) · sem foto: \(map(.withoutPhotoCount) | add)",
        "- **Chamadas externas:** \(map(.apiCalls) | add) · **retentativas nos provedores:** \(map(.summary.retries // 0) | add) · erros registrados: \(map(.errorCount) | add)"
      ' "${files[@]}"
    fi
    if [[ -s $WORK/status.json ]]; then
      jq -r '
        if (.pending | length) == 0 then "- **Cidades com falha pendentes:** nenhuma"
        else
          "- **Cidades com falha pendentes (\(.pending | length)):** " + (.pending | map("\(.city)/\(.state) [\(.sources | join(", "))]") | join("; ")),
          "- **Fontes afetadas:** " + ([.pending[].sources[]] | unique | join(", "))
        end' "$WORK/status.json"
    fi
    echo
    if [[ $FINAL_STATE == COMPLETED ]]; then
      echo '**Próxima ação:** nenhuma. Catálogo sincronizado sem pendências.'
    elif [[ $FINAL_STATE == COMPLETED_WITH_ERRORS ]]; then
      echo '**Próxima ação:** rode o workflow manualmente com `mode = recover` (ou `POST /catalog/sync/recovery` com o token). Só as cidades/fontes pendentes são refeitas; não é preciso reiniciar as 46 cidades.'
    else
      echo '**Próxima ação:** verifique a mensagem de erro acima. Se a execução ficou RUNNING, rode o workflow de novo: o checkpoint retoma de onde parou.'
    fi
  } >> "$SUMMARY_FILE"
}

cleanup() {
  local code=$?
  set +e
  summary
  rm -rf -- "$WORK"
  exit "$code"
}
trap cleanup EXIT

# Pausa em segundos inteiros.
nap() { local seconds=${1:-0}; ((seconds > 0)) && sleep "$seconds"; return 0; }

backoff() { # $1 = tentativa (1, 2, ...)
  local attempt=$1 delay=$BACKOFF_BASE i
  for ((i = 1; i < attempt; i++)); do
    delay=$((delay * 2))
    ((delay >= BACKOFF_MAX)) && { delay=$BACKOFF_MAX; break; }
  done
  ((delay > BACKOFF_MAX)) && delay=$BACKOFF_MAX
  echo "$delay"
}

# Uma chamada HTTP. Resultado em HTTP_CODE, $WORK/body e RETRY_AFTER (segundos, vazio se ausente).
http() { # $1 = método, $2 = caminho
  local out
  rm -f "$WORK/headers"
  out=$(curl --silent --show-error --connect-timeout "$CONNECT_TIMEOUT" --max-time "$CURL_MAX_TIME" \
    --request "$1" --header "@$WORK/auth.hdr" --dump-header "$WORK/headers" \
    --output "$WORK/body" --write-out '%{http_code}' "$API_URL$2" 2> "$WORK/curl.err") || out=000
  HTTP_CODE=$out
  RETRY_AFTER=$(sed -n 's/^[Rr]etry-[Aa]fter:[[:space:]]*\([0-9][0-9]*\)[[:space:]]*$/\1/p' "$WORK/headers" 2>/dev/null | head -n 1)
  [[ $HTTP_CODE == 000 ]] && : > "$WORK/body"
  return 0
}

wait_before_retry() { # $1 = tentativa que acabou de falhar
  local delay
  delay=$(backoff "$1")
  if [[ -n $RETRY_AFTER ]]; then
    delay=$RETRY_AFTER
    ((delay > RETRY_AFTER_MAX)) && delay=$RETRY_AFTER_MAX
  fi
  RETRIES=$((RETRIES + 1))
  log "  nova tentativa em ${delay} s (tentativa $1 de $MAX_ATTEMPTS)."
  nap "$delay"
}

lease_seconds_left() { # lê $WORK/body (JSON da execução); imprime os segundos até o lease vencer (0 se não há lease)
  jq -r 'if .leaseUntil == null then 0
         else ((.leaseUntil | sub("\\.[0-9]+$"; "") + "Z" | fromdateiso8601) - now | floor | if . < 0 then 0 else . end) end' \
    "$WORK/body" 2>/dev/null || echo 0
}

# Depois de timeout/409 em um passo, pergunta ao servidor se o passo terminou em vez de repetir às cegas.
# Retorna 0 se houve avanço (resposta da execução fica em $WORK/body), 1 se é para repetir o passo.
consult_step() { # $1 = id, $2 = checkpoint antes do passo
  local poll left
  for ((poll = 1; poll <= POLL_ATTEMPTS; poll++)); do
    http GET "/catalog/sync/runs/$1"
    if [[ $HTTP_CODE == 200 ]] && jq -e . "$WORK/body" > /dev/null 2>&1; then
      if jq -e --argjson cp "$2" '.done or .nextCityIndex > $cp' "$WORK/body" > /dev/null; then
        log "  o servidor concluiu o passo (checkpoint avançou); seguindo sem repetir."
        return 0
      fi
      left=$(lease_seconds_left)
      if ((left <= 0)); then
        return 1
      fi
      ((left > RETRY_AFTER_MAX)) && left=$RETRY_AFTER_MAX
      log "  o servidor ainda processa o passo (lease por mais ${left} s); aguardando."
      nap "$left"
    else
      RETRIES=$((RETRIES + 1))
      nap "$(backoff "$poll")"
    fi
  done
  return 1
}

# Chamada com retentativas. $1 = método, $2 = caminho, $3 = id da execução (só para passos), $4 = checkpoint.
# Sucesso: retorna 0 com o corpo em $WORK/body (ou vazio para 204). Falhas fatais retornam 2; esgotado, 3.
request() {
  local method=$1 path=$2 id=${3:-} checkpoint=${4:-0} attempt
  for ((attempt = 1; attempt <= MAX_ATTEMPTS; attempt++)); do
    http "$method" "$path"
    case $HTTP_CODE in
      200|201|204) return 0 ;;
      401|403)
        fail "Acesso ao catálogo negado (HTTP $HTTP_CODE). Confira o segredo CATALOG_SYNC_TOKEN."
        REASON="acesso negado (HTTP $HTTP_CODE)"
        return 2 ;;
      409|429|502|503|504|500|000)
        log "Catálogo respondeu HTTP $HTTP_CODE em $method $path."
        local retry_after=$RETRY_AFTER
        if [[ -n $id ]] && consult_step "$id" "$checkpoint"; then
          return 0
        fi
        RETRY_AFTER=$retry_after
        if ((attempt < MAX_ATTEMPTS)); then
          wait_before_retry "$attempt"
        fi ;;
      *)
        fail "Falha ao chamar o catálogo (HTTP $HTTP_CODE em $method $path)."
        REASON="HTTP $HTTP_CODE inesperado em $method $path"
        return 2 ;;
    esac
  done
  fail "Retentativas esgotadas em $method $path (último HTTP $HTTP_CODE)."
  REASON="retentativas esgotadas em $method $path (HTTP $HTTP_CODE)"
  return 3
}

warm_up() {
  local attempt code
  for ((attempt = 1; attempt <= WARMUP_ATTEMPTS; attempt++)); do
    code=$(curl --silent --output /dev/null --connect-timeout "$CONNECT_TIMEOUT" --max-time 30 \
      --write-out '%{http_code}' "$API_URL/health" 2> /dev/null) || code=000
    if [[ $code == 200 ]]; then
      log "API pronta (tentativa $attempt)."
      return 0
    fi
    log "API ainda iniciando (cold start; tentativa $attempt de $WARMUP_ATTEMPTS, HTTP $code)."
    ((attempt < WARMUP_ATTEMPTS)) && nap "$WARMUP_DELAY"
  done
  fail 'A API não respondeu ao /health.'
  REASON='API fora do ar (sem resposta ao /health)'
  return 2
}

save_run() { # guarda o JSON da execução atual e atualiza LAST_RUN
  if ! jq -e '.id' "$WORK/body" > /dev/null 2>&1; then
    fail 'Resposta da API não é uma execução válida.'
    REASON='resposta inválida da API'
    return 2
  fi
  FINAL_ID=$(jq -r '.id' "$WORK/body")
  LAST_RUN="$WORK/run-$FINAL_ID.json"
  cp "$WORK/body" "$LAST_RUN"
  FINAL_STATE=$(jq -r '.state // .status' "$LAST_RUN")
}

# Processa os passos de uma execução até ela terminar. 0 = terminou; 1 = parou sem avançar; 2/3 = falha.
run_steps() {
  local id checkpoint stalls=0 n rc
  id=$(jq -r '.id' "$LAST_RUN")
  for ((n = 1; n <= MAX_STEPS; n++)); do
    jq -e '.done' "$LAST_RUN" > /dev/null && return 0
    checkpoint=$(jq -r '.nextCityIndex' "$LAST_RUN")
    request POST "/catalog/sync/runs/$id/step" "$id" "$checkpoint"
    rc=$?
    ((rc != 0)) && return $rc
    save_run || return 2
    log "Execução $id: $(jq -r '"\(.nextCityIndex)/\(.totalCities) cidades · \(.state) · erros \(.errorCount)"' "$LAST_RUN")"
    jq -e '.done' "$LAST_RUN" > /dev/null && return 0
    if [[ $(jq -r '.nextCityIndex' "$LAST_RUN") == "$checkpoint" ]]; then
      stalls=$((stalls + 1))
      if ((stalls >= STALL_LIMIT)); then
        REASON="execução parada sem avançar o checkpoint ($(jq -r '.state' "$LAST_RUN"))"
        return 1
      fi
    else
      stalls=0
    fi
    nap "$STEP_PAUSE"
  done
  REASON="limite de $MAX_STEPS passos atingido"
  return 1
}

start_run() { # $1 = full|recover; deixa a execução em LAST_RUN; 0 = ok, 4 = nada pendente
  local rc
  if [[ $1 == recover ]]; then
    request POST '/catalog/sync/recovery'
  else
    request POST "/catalog/sync/runs?dryRun=$DRY_RUN&trigger=$TRIGGER"
  fi
  rc=$?
  ((rc != 0)) && return $rc
  if [[ $HTTP_CODE == 204 ]]; then
    NO_PENDING=true
    return 4
  fi
  save_run || return 2
  if [[ $1 == full ]] && ! jq -e --argjson dry "$DRY_RUN" '.dryRun == $dry' "$LAST_RUN" > /dev/null; then
    fail 'A execução em aberto usa outro valor de dry-run.'
    REASON='execução em aberto com outro valor de dry-run'
    return 2
  fi
  log "Execução $FINAL_ID ($(jq -r '.triggerSource' "$LAST_RUN")): $(jq -r '"\(.nextCityIndex)/\(.totalCities) cidades, estado \(.state)"' "$LAST_RUN")"
  return 0
}

fetch_status() { # melhor esforço: pendências acumuladas para o resumo
  http GET '/catalog/sync/status'
  if [[ $HTTP_CODE == 200 ]] && jq -e '.pending' "$WORK/body" > /dev/null 2>&1; then
    cp "$WORK/body" "$WORK/status.json"
  fi
}

exit_with() { # $1 = código; imprime a anotação do GitHub conforme o estado final
  local code=$1
  fetch_status
  case $FINAL_STATE in
    COMPLETED)
      [[ $code == 0 ]] && echo "::notice title=Catálogo::Sincronização concluída sem pendências (execução ${FINAL_ID})." ;;
    COMPLETED_WITH_ERRORS)
      echo "::error title=Catálogo com pendências::Execução ${FINAL_ID} terminou com erros de provedores externos. Rode o workflow com mode=recover para refazer só as cidades/fontes pendentes." ;;
    *)
      echo "::error title=Catálogo não concluído::${REASON:-falha inesperada}. O checkpoint permite retomar rodando o workflow de novo." ;;
  esac
  exit "$code"
}

main() {
  local rc round
  warm_up || { FINAL_STATE='FALHA_FATAL'; exit_with 2; }

  if [[ $MODE == recover ]]; then
    start_run recover
    rc=$?
    if ((rc == 4)); then
      FINAL_STATE=COMPLETED
      REASON='nenhuma pendência para recuperar'
      exit_with 0
    fi
  else
    start_run full
    rc=$?
  fi
  if ((rc != 0)); then FINAL_STATE='FALHA_FATAL'; exit_with 2; fi

  run_steps
  rc=$?
  if ((rc == 2 || rc == 3)); then FINAL_STATE='FALHA_FATAL'; exit_with 2; fi
  if ((rc == 1)); then exit_with 1; fi

  # A execução terminou. Só COMPLETED conta como sucesso; COMPLETED_WITH_ERRORS entra em recuperação direcionada.
  for ((round = 1; round <= RECOVERY_ROUNDS; round++)); do
    [[ $FINAL_STATE == COMPLETED ]] && exit_with 0
    [[ $FINAL_STATE == COMPLETED_WITH_ERRORS ]] || break
    if [[ $(jq -r '.dryRun' "$LAST_RUN") == true ]]; then
      REASON='simulação (dry-run) terminou com erros; não há recuperação para simulações'
      exit_with 1
    fi
    log "Rodada de recuperação $round de $RECOVERY_ROUNDS: aguardando ${RECOVERY_WAIT} s para os provedores externos se recuperarem."
    nap "$RECOVERY_WAIT"
    start_run recover
    rc=$?
    if ((rc == 4)); then
      REASON='a API não reconhece pendências para uma execução com erros'
      exit_with 1
    fi
    if ((rc != 0)); then FINAL_STATE='FALHA_FATAL'; exit_with 2; fi
    RECOVERY_DONE=$((RECOVERY_DONE + 1))
    run_steps
    rc=$?
    if ((rc == 2 || rc == 3)); then FINAL_STATE='FALHA_FATAL'; exit_with 2; fi
    if ((rc == 1)); then exit_with 1; fi
  done

  if [[ $FINAL_STATE == COMPLETED ]]; then
    exit_with 0
  fi
  if [[ $FINAL_STATE == COMPLETED_WITH_ERRORS ]]; then
    REASON="ainda há pendências depois de $RECOVERY_DONE rodada(s) de recuperação"
    exit_with 1
  fi
  REASON="estado final inesperado: $FINAL_STATE"
  exit_with 1
}

main
