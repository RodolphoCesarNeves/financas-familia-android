# Finanças da Família — Android

Aplicativo Android nativo para organização das despesas familiares, acompanhamento de pagamentos, cálculo de saldos entre responsáveis e manutenção de backup JSON compartilhável.

## Sumário

- [Visão geral](#visão-geral)
- [Funcionalidades](#funcionalidades)
- [Arquitetura](#arquitetura)
- [Modelo de dados](#modelo-de-dados)
- [Persistência e backup JSON](#persistência-e-backup-json)
- [Regras financeiras](#regras-financeiras)
- [Filtros e relatórios](#filtros-e-relatórios)
- [Testes](#testes)
- [Ambiente e compilação](#ambiente-e-compilação)
- [CI e artefatos](#ci-e-artefatos)
- [Estrutura do projeto](#estrutura-do-projeto)

## Visão geral

O app é desenvolvido em Kotlin, usando APIs nativas do Android. Os dados financeiros ficam armazenados localmente no aparelho. O backup JSON pode ser criado, importado ou vinculado a um arquivo escolhido pelo usuário no armazenamento do Android — inclusive em provedores de arquivos como Google Drive, quando disponíveis no dispositivo.

Não há servidor próprio, banco remoto ou sincronização automática entre aparelhos em tempo real. A sincronização entre dispositivos acontece por meio do arquivo JSON compartilhado.

## Funcionalidades

### Despesas e pessoas

- Pessoas padrão: Rodolpho e Anny.
- Cadastro de outros usuários/devedores.
- Tipos de despesa: compartilhada, filho, exclusiva e terceiro.
- Identificação de pagador e devedor.
- Categorias padrão e personalizadas.
- Ícones sugeridos conforme categoria, descrição ou tipo.
- Datas de compra e histórico mensal.

### Parcelamento e pagamentos

- Valores armazenados em centavos inteiros para evitar erros de ponto flutuante.
- Parcelamento com distribuição exata dos centavos restantes.
- Identificação da parcela atual, total de parcelas e saldo restante.
- Edição de parcelas futuras sem reescrever o histórico já pago.
- Marcação individual ou em lote como paga.
- Geração da próxima parcela quando aplicável.
- Resumo de valores pagos e em aberto.
- Cálculo do saldo líquido entre Rodolpho e Anny e apuração de valores de terceiros.

### Despesas recorrentes e atrasos

- Criação automática de despesas recorrentes nos meses seguintes.
- Identificação de uma série recorrente por `seriesId`.
- Prevenção de duplicação da mesma série no mês de destino.
- Edição ou encerramento da recorrência a partir do mês selecionado, preservando o histórico anterior conforme as regras da operação.
- Transporte de despesas não pagas para meses seguintes como atrasos.
- Preservação do registro original e prevenção de duplicação no transporte de atrasos.

### Pesquisa, filtros e organização

- Filtro por usuário, incluindo a opção **Todos**.
- Filtro por categoria e situação: pagas, pendentes ou em atraso.
- Opção para mostrar somente despesas recorrentes.
- Pesquisa textual por descrição, categoria, pessoa, data e situação.
- Ordenação por valor, descrição ou data.
- Agrupamento de despesas por pagador ou devedor.
- Filtros de apresentação não removem nem alteram os registros persistidos.

### Relatórios PDF

- Geração de relatório mensal.
- Exportação e compartilhamento pelo mecanismo nativo de compartilhamento do Android.
- Compartilhamento do PDF por URI de conteúdo com acesso temporário de leitura.
- Nome de arquivo validado antes de disponibilizar o conteúdo.
- Relatório respeita o filtro de usuário selecionado na tela.
- Exportação mensal em CSV compatível com Excel e planilhas, com colunas de data, descrição, tipo, categoria, pagador, devedor, valor, parcela, situação, atraso e recorrência.
- O CSV usa UTF-8 com BOM e separador `;` para facilitar a abertura em configurações brasileiras, escapa aspas e delimitadores e neutraliza textos que poderiam ser interpretados como fórmulas de planilha.
- A exportação respeita o filtro de usuário selecionado e utiliza o seletor de documentos do Android para escolher onde salvar.

## Arquitetura

O projeto utiliza uma arquitetura Android nativa simples, organizada em uma camada de interface/orquestração e uma camada de regras de domínio.

```mermaid
flowchart TD
    UI["MainActivity\nInterface e fluxos do app"]
    DOMAIN["FinanceMath\nRegras financeiras e operações puras"]
    STORAGE["SharedPreferences\nDados locais por mês e preferências"]
    JSON["Backup JSON\nImportar, exportar e sincronizar"]
    SAF["Android Storage Access Framework\nSeletor e permissões persistentes"]
    PDF["PdfDocument\nGeração do relatório"]
    PROVIDER["ReportContentProvider\nCompartilhamento seguro do PDF"]
    USER["Usuário"]

    USER --> UI
    UI --> DOMAIN
    UI <--> STORAGE
    UI <--> JSON
    JSON <--> SAF
    UI --> PDF
    PDF --> PROVIDER
    PROVIDER --> USER
```

### Componentes principais

| Componente | Responsabilidade |
|---|---|
| `MainActivity.kt` | Interface, navegação mensal, formulários, filtros, persistência, fluxo de backup e geração do PDF. |
| `FinanceMath.kt` | Modelos de domínio e funções de cálculo, parcelamento, recorrência, filtros, agrupamentos, pagamentos e mesclagem do backup. |
| `ReportContentProvider.kt` | Expõe PDFs do cache por URI de conteúdo somente leitura para compartilhamento com outros apps. |
| `FinanceMathTest.kt` | Testes unitários das regras financeiras e transformações de dados. |

### Tecnologias e decisões

- Kotlin e Android SDK.
- Android Gradle Plugin e Gradle Wrapper.
- JDK 17.
- Interface construída com componentes nativos Android.
- `SharedPreferences` para armazenamento local.
- `org.json` para leitura e escrita do backup.
- Android Storage Access Framework para selecionar arquivos e persistir permissões URI.
- `PdfDocument` para geração de PDF.
- JUnit 4 para testes unitários.
- Executor de thread única para operações de escrita do backup vinculado, evitando concorrência entre gravações.

A lógica de domínio fica concentrada em funções testáveis de `FinanceMath`; a Activity coordena os eventos da interface e a integração com os recursos Android.

## Modelo de dados

### Despesa

O modelo `Expense` contém, entre outros, os seguintes campos:

| Campo | Finalidade |
|---|---|
| `id` | Identificador único do registro. |
| `seriesId` | Identificador da série de parcelas ou recorrência. |
| `title` | Descrição da despesa. |
| `amount` | Valor devido no mês, em centavos. |
| `kind` | Tipo: compartilhada, filho, exclusiva ou terceiro. |
| `payer` / `debtor` | Responsável pelo pagamento e pessoa relacionada à dívida. |
| `category` | Categoria da despesa. |
| `installmentAmount` | Valor da parcela em centavos. |
| `remaining` | Quantidade de parcelas restantes. |
| `totalAmount` | Valor total do parcelamento. |
| `installmentNumber` / `totalInstallments` | Posição e quantidade total de parcelas. |
| `isPaid` / `isArrears` | Situação do pagamento e indicação de atraso. |
| `purchaseDate` | Data de compra em formato ISO. |
| `isRecurring` | Indica se a despesa pertence a uma série recorrente. |

As despesas são agrupadas por mês usando chaves no formato `AAAA-MM`.

## Persistência e backup JSON

### Armazenamento local

- Despesas mensais ficam em `SharedPreferences`, usando a chave do mês `AAAA-MM`.
- Usuários adicionais e categorias personalizadas são armazenados separadamente.
- O URI do arquivo vinculado é mantido nas preferências do aplicativo.
- O filtro de usuário e os demais filtros de tela são estados de apresentação; não alteram os dados financeiros nem o conteúdo do backup.

### Formato e compatibilidade

- Versão atual do esquema: `schemaVersion: 2`.
- Arquivos legados sem versão explícita continuam aceitos.
- Versões inválidas ou superiores à versão suportada são recusadas.
- O app verifica se o JSON contém chaves reconhecidas antes de tratá-lo como backup.
- Dados de usuários, categorias e meses são incluídos no fluxo de backup.

### Vincular, exportar e importar

- O usuário escolhe o arquivo por meio do seletor de documentos do Android.
- O app solicita e mantém permissões de leitura/gravação quando o provedor oferece suporte.
- Alterações locais atualizam o arquivo vinculado.
- O vínculo é confirmado após a gravação bem-sucedida da mesclagem.

### Sincronização e conflitos

A mesclagem usa o identificador da despesa dentro de cada mês:

1. Registros existentes apenas no aparelho ou apenas no arquivo são identificados como diferenças.
2. Registros com o mesmo ID e conteúdo diferente são tratados como conflito.
3. A revisão individual permite escolher a versão local ou a versão do arquivo para cada diferença.
4. **Aceitar TODAS do arquivo** resolve todas as diferenças usando o JSON como fonte principal naquela sincronização: substitui registros conflitantes e aplica exclusões representadas pela ausência de registros no arquivo.
5. **Cancelar sincronização** interrompe o fluxo sem aplicar as escolhas.

> Atenção: aceitar todas as alterações do arquivo pode substituir edições locais e remover registros que não estejam no JSON. Antes de usar essa opção em um aparelho com alterações próprias, confirme que o arquivo é a cópia que deve prevalecer.

A importação usa IDs para evitar duplicação de registros já existentes. A mesma cópia do backup, quando sincronizada novamente sem novas alterações locais, não deve criar despesas duplicadas.

## Regras financeiras

- Valores monetários são representados por `Long` em centavos.
- O cálculo de parcelas distribui os centavos excedentes nas primeiras parcelas, garantindo que a soma corresponda exatamente ao total.
- Despesas compartilhadas e do filho participam do rateio entre os responsáveis.
- Despesas exclusivas e de terceiros seguem regras próprias de devedor.
- Despesas pagas são preservadas no histórico e não entram no saldo em aberto.
- O pagamento de uma parcela pode gerar a parcela seguinte.
- A rolagem de atrasos e a geração de recorrências evitam duplicação por identificador/série.

## Filtros e relatórios

Os filtros são aplicados sobre uma projeção da lista mensal. A lista completa continua sendo usada para operações de gravação e cálculos que não devem depender do filtro visual.

O filtro por usuário considera pagador ou devedor, conforme o tipo da despesa. O filtro selecionado também é aplicado à visualização/exportação do relatório mensal.

## Testes

Os testes unitários ficam em `app/src/test/java/com/rodolpho/despesasfamilia/FinanceMathTest.kt` e cobrem regras como:

- Opções e comportamento do filtro por usuário.
- Pesquisa, categoria, situação, recorrência e ordenação.
- Parcelamento e distribuição exata de centavos.
- Pagamentos individuais e em lote.
- Cálculo de dívidas e saldo entre responsáveis.
- Transporte de atrasos.
- Geração, edição, encerramento e exclusão de recorrências futuras.
- Compatibilidade e validação do esquema JSON.
- Mesclagem de backup, conflitos, instalação nova, aceitação em lote e idempotência.
- Validação do nome de arquivos PDF.

Execute a suíte com:

```bash
./gradlew testDebugUnitTest
```

## Ambiente e compilação

### Requisitos

- JDK 17.
- Android SDK com plataforma de compilação 36.
- Android SDK Build Tools compatíveis com o Android Gradle Plugin configurado.
- Windows: use `gradlew.bat`; Linux/macOS: use `./gradlew`.

### Compilar e testar

Linux/macOS:

```bash
./gradlew testDebugUnitTest assembleDebug
```

Windows PowerShell:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

APK debug:

`app/build/outputs/apk/debug/app-debug.apk`

Configuração Android atual: `minSdk 26`, `targetSdk 35`, `compileSdk 36`, `versionCode 2`, `versionName 1.1`.

## CI e artefatos

O workflow [Android checks](.github/workflows/android-checks.yml) é executado em:

- Push para `main`.
- Push para branches `fix/**`.
- Pull requests.
- Execução manual (`workflow_dispatch`).

O job configura JDK 17 e Gradle, executa:

```bash
./gradlew testDebugUnitTest assembleDebug --stacktrace
```

Em caso de sucesso, publica `app-debug.apk` como artefato `financas-familia-debug-apk`, com retenção de 14 dias. O artefato deve ser baixado na página da execução correspondente do GitHub Actions.

## Estrutura do projeto

```text
.
├── .github/
│   └── workflows/
│       └── android-checks.yml
├── app/
│   ├── build.gradle.kts
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── java/com/rodolpho/despesasfamilia/
│       │   │   ├── MainActivity.kt
│       │   │   ├── FinanceMath.kt
│       │   │   └── ReportContentProvider.kt
│       │   └── res/drawable/ic_finance.xml
│       └── test/
│           └── java/com/rodolpho/despesasfamilia/
│               └── FinanceMathTest.kt
├── gradle/
│   └── wrapper/
├── build.gradle.kts
├── gradle.properties
├── gradlew
├── gradlew.bat
├── settings.gradle.kts
└── README.md
```

---

Documentação mantida junto ao código-fonte. Atualize este arquivo sempre que novos recursos, regras de negócio, componentes ou decisões arquiteturais forem incorporados.
