#!/usr/bin/env bash
set -euo pipefail

image="$1"
summary_title="$2"
deadline=$((SECONDS + 600))

read_within_deadline() {
  local remaining=$((deadline - SECONDS))
  (( remaining > 0 )) || return 1
  timeout "${remaining}s" "$@"
}

ready=0
while (( SECONDS < deadline )); do
  if app="$(read_within_deadline az containerapp show -g "$RESOURCE_GROUP" -n "$CONTAINER_APP" \
      --query '{revision:properties.latestRevisionName, readyRevision:properties.latestReadyRevisionName, image:properties.template.containers[0].image, mode:properties.configuration.activeRevisionsMode, traffic:properties.configuration.ingress.traffic, fqdn:properties.configuration.ingress.fqdn}' -o json)"; then
    revision="$(jq -r '.revision // empty' <<< "$app")"
    fqdn="$(jq -r '.fqdn // empty' <<< "$app")"
    # Em modo Single, o tráfego segue a última revisão pronta.
    if [[ -n "$revision" && -n "$fqdn" ]] &&
        jq -e --arg image "$image" --arg revision "$revision" '
          (.readyRevision // "") as $ready
          | .image == $image and ($ready == "" or $ready == $revision)
          and (.mode == "Single" or (.mode == "Multiple" and (
            [.traffic[]? | select((.weight // 0) > 0)]
            | (map(.weight) | add) == 100
              and all(.[]; .latestRevision == true or .revisionName == $revision)
          )))' <<< "$app" > /dev/null &&
        state="$(read_within_deadline az containerapp revision show -g "$RESOURCE_GROUP" -n "$CONTAINER_APP" \
          --revision "$revision" \
          --query '{active:properties.active, healthState:properties.healthState, runningState:properties.runningState, image:properties.template.containers[0].image}' -o json)" &&
        jq -e --arg image "$image" '
          .active == true and .healthState == "Healthy"
          and (.runningState == "Running" or .runningState == "RunningAtMaxScale")
          and .image == $image' <<< "$state" > /dev/null; then
      ready=1
      break
    fi
  fi
  read_within_deadline sleep 10 || break
done

if (( ! ready )); then
  echo "::error::A revisão com a imagem esperada não ficou saudável e com todo o tráfego em 10 minutos."
  exit 1
fi

for attempt in {1..18}; do
  if curl --fail --silent --show-error --max-time 20 "https://${fqdn}/health" |
      jq -e '.status == "UP"' > /dev/null; then
    printf '### %s\n\n- Imagem: `%s`\n- Revisão: `%s`\n- `GET /health`: `UP`\n\n' \
      "$summary_title" "$image" "$revision" >> "$GITHUB_STEP_SUMMARY"
    exit 0
  fi
  if (( attempt < 18 )); then sleep 10; fi
done

echo "::error::O endpoint /health da aplicação não retornou status UP."
exit 1
