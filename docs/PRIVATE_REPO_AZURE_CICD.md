# CI/CD Azure — Rota Cultural

O repositório `Guia-Cultural/rc-service` é **público**, por decisão do grupo. O deploy fica desligado enquanto `ENABLE_AZURE_DEPLOY` estiver ausente ou tiver um valor diferente de `true`.

## Fluxo do workflow

1. Push na `main`, PR para a `main` e execução manual rodam `./mvnw -B -ntp clean verify` com Java 25 e MySQL 8 isolado no runner. O deploy exige testes aprovados, execução na `main` e a variável de ativação. PRs executam apenas os testes.
2. No deploy, o workflow compara o início e o fim do push em `src/main/resources/db/migration/`. Se houve mudança, um administrador deve aplicar previamente as migrações DDL pendentes e definir `MIGRATIONS_APPLIED_SHA` com o SHA exato do commit. Uma execução manual exige essa confirmação para o SHA selecionado, pois pode repetir um push bloqueado. Essa checagem compara o SHA informado, sem acessar o banco de produção.
3. Com a aprovação do GitHub Environment `production`, o job autentica via OIDC no Azure. O Maven Jib compila e publica `acrrotacultural26.azurecr.io/rc-service:<SHA do commit>`. O workflow compara o digest calculado pelo Jib com o retornado pelo ACR para a tag do commit.
4. Antes de atualizar, o job registra a imagem do template e a última revisão pronta como outputs e no resumo. Se o Express omitir `latestReadyRevisionName`, o workflow tenta identificar uma única revisão ativa e saudável com a mesma imagem. Quando a revisão fica indeterminada, o resumo ainda registra a imagem para rollback.
5. O job usa `az containerapp update --image` para apontar `rc-service-api` ao digest no ACR. A atualização solicita apenas a troca da imagem e conserva as configurações existentes da aplicação.
6. O workflow aguarda, por até dez minutos, a revisão mais recente estar ativa, com estado `Healthy` e execução `Running` ou `RunningAtMaxScale`. O template da aplicação e o da revisão precisam corresponder exatamente à imagem solicitada. Em modo de revisão única (`Single`), o tráfego segue a última revisão pronta. Em modo `Multiple`, todas as rotas com peso positivo precisam totalizar 100% e apontar para a nova revisão, pelo nome ou por `latestRevision: true`.
7. Depois de confirmar revisão e tráfego, o job consulta `GET /health` via HTTPS com novas tentativas até receber JSON com `"status":"UP"`. O resumo registra a imagem e a revisão verificadas. Se a atualização falhar após ser tentada ou a verificação falhar, o job reaplica a imagem anterior e repete as verificações de revisão, tráfego e `/health`. O resultado do job continua sendo falha mesmo que o rollback seja verificado.

## Checklist de ativação — BLOQUEADO POR CONFIGURAÇÃO

Antes da primeira janela de ativação, confirme cada item com os administradores. A existência e a configuração da credencial federada e do Environment ainda precisam ser verificadas.

- [ ] **GitHub Environment `production`** com revisores obrigatórios e regra que permite deploy apenas da branch `main`. Confira também se a `main` reúne a versão completa que o grupo aprovou para produção.
- [ ] **Credencial federada no Microsoft Entra ID** com issuer `https://token.actions.githubusercontent.com`, subject `repo:Guia-Cultural/rc-service:environment:production` e audience `api://AzureADTokenExchange`. O principal do workflow autentica por OIDC, sem client secret.
- [ ] **RBAC de privilégio mínimo.** No ACR `acrrotacultural26`, conceda `AcrPush` no escopo do registry, compatível com o modo de autorização configurado, e leitura do recurso nesse mesmo escopo para `az acr show`. Para `rc-service-api`, use uma role restrita à Container App existente, com leitura da aplicação e revisões e atualização da aplicação. Confirme se a CLI requer leitura adicional de algum recurso vinculado e, se necessário, limite-a a esse recurso. A identidade de runtime `id-rc-service` é gerenciada separadamente.
- [ ] **Variáveis de Actions** `AZURE_CLIENT_ID`, `AZURE_TENANT_ID` e `AZURE_SUBSCRIPTION_ID` com os identificadores da identidade federada e da assinatura esperada `de7d7912-a0cf-438f-9a3a-e7c985dc794a`.
- [ ] **Variável `MIGRATIONS_APPLIED_SHA`** com o SHA inteiro do commit, após aplicar qualquer DDL pendente com credencial administrativa. Se um push ficar bloqueado por migração, mantenha o deploy desabilitado até confirmar o schema para a versão a publicar. O próximo push é comparado apenas com o seu próprio SHA anterior.
- [ ] **Compatibilidade com Container Apps Express.** Em ambiente autorizado, confirme que `az containerapp update --image` preserva a configuração da aplicação e que a CLI retorna os campos de revisão e tráfego usados na verificação. O histórico do projeto registra limitações de CLI no Express. Se o comando falhar, interrompa a ativação e investigue.
- [ ] **Variável de repositório `ENABLE_AZURE_DEPLOY`** mantida ausente ou em `false` até a janela combinada. Depois de concluir os itens acima, defina `true` para testar primeiro com `workflow_dispatch`, na `main`, e aprove a execução no Environment. Ao encerrar a janela, remova a variável ou defina `false` se o deploy ainda precisar ficar desligado.

## Rollback manual e teste

Na janela combinada, execute primeiro `workflow_dispatch` na `main` com o schema confirmado para aquele SHA. Após a aprovação, acompanhe a revisão, o tráfego e o resultado do `/health`. Copie a referência completa com digest da seção **Versão anterior** no resumo do job. Confirme que o manifesto ainda está no ACR. Use essa referência para ensaiar a restauração de uma versão conhecida em ambiente equivalente ou na janela de produção aprovada.

```bash
az containerapp update \
  --resource-group rg-rotacultural \
  --name rc-service-api \
  --image '<referência completa com o digest anterior registrado no resumo>'
```

Aguarde a revisão com o digest restaurado ficar saudável e receber o tráfego da aplicação. Em seguida, confirme `"status":"UP"` em `https://<fqdn-da-aplicação>/health`. O rollback troca a imagem. A versão anterior precisa ser compatível com o schema já aplicado. Para ensaiar a falha que aciona o rollback automático, use um ambiente equivalente fora de produção com uma imagem anterior saudável.
