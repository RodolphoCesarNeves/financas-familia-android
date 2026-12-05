# Finanças da Família para Android

Aplicativo Android para controlar despesas do casal, do filho e de outros devedores. Os dados ficam no aparelho e podem ser copiados para um arquivo no Google Drive.

## Recursos

- Usuários padrão Rodolpho e Anny, com cadastro reutilizável de outros devedores.
- Despesas compartilhadas, do filho, exclusivas e de terceiros.
- Categorias sugeridas e personalizadas, com ícones por categoria.
- Parcelas exatas em centavos, histórico de pagamentos e saldo líquido entre o casal.
- Edição de despesa e parcelas futuras, data de compra e pagamento de fatura em lote.
- PDF mensal para salvar ou compartilhar e ícones por categoria ou descrição.
- Despesas não pagas carregadas para os meses seguintes como atrasos.
- Exportação, importação e sincronização JSON por mesclagem, com escolha de versão em caso de conflito.
- Arquivo JSON selecionável no armazenamento local ou no Google Drive pelo seletor do Android.

## Backup JSON e sincronização

- O formato atual usa `schemaVersion: 2`; arquivos antigos sem versão continuam aceitos como legado.
- Arquivos com versão desconhecida ou superior são recusados para evitar sobrescrever dados de versões futuras.
- Ao vincular um arquivo, o aplicativo exige permissões persistentes de leitura e gravação.
- Alterações de despesas, usuários e categorias atualizam o arquivo vinculado.
- A sincronização mescla os meses e solicita uma escolha quando a mesma despesa foi modificada nos dois locais.
- O vínculo só é confirmado depois da gravação da mesclagem no arquivo selecionado.

## Integração contínua

O GitHub Actions executa `testDebugUnitTest` e `assembleDebug` em pushes e pull requests. O APK de depuração fica disponível como artefato da execução por 14 dias.

## Compilar e testar

Com o Android SDK instalado e o JDK 17 configurado:

```powershell
./gradlew testDebugUnitTest assembleDebug
```

O APK de depuração é gerado em `app/build/outputs/apk/debug/app-debug.apk`.
