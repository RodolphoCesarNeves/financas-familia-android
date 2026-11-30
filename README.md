# Finanças da Família para Android

Aplicativo Android para controlar despesas do casal, do filho e de outros devedores. Os dados ficam no aparelho e podem ser copiados para um arquivo no Google Drive.

## Recursos

- Usuários padrão Rodolpho e Anny, com cadastro reutilizável de outros devedores.
- Despesas compartilhadas, do filho, exclusivas e de terceiros.
- Categorias sugeridas e personalizadas, com ícones por categoria.
- Parcelas exatas em centavos, histórico de pagamentos e saldo líquido entre o casal.
- Despesas não pagas carregadas para os meses seguintes como atrasos.
- Backup opcional no Drive através do seletor de arquivos Android.

## Compilar e testar

Com o Android SDK instalado e o JDK 17 configurado:

```powershell
./gradlew testDebugUnitTest assembleDebug
```

O APK de depuração é gerado em `app/build/outputs/apk/debug/app-debug.apk`.
