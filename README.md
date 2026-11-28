# EV Motor — Simulador de Motor para Nissan Leaf ZE1

Aplicação Android (Kotlin + Jetpack Compose) que transforma um veículo elétrico num carro com som de motor e caixa de velocidades virtual em tempo real, lendo **velocidade**, **posição do pedal do acelerador**, **travão** e **alavanca** diretamente do barramento **CAR-CAN** de um **Nissan Leaf ZE1** através de um adaptador OBD2 Bluetooth **Vgate iCar Pro 2S**.

---

## Funcionalidades

- **Cockpit com Conta-Rotações Dinâmico:** RPM virtuais, mudança atual (`P / R / N / 1..6`), velocidade, barra de acelerador, travão e pressão de turbo.
- **4 Perfis de Motor Sintetizados em Tempo Real (baixa latência via `AudioTrack`):**
  - **V8 Muscle** (6.2L Cross-Plane, som grave pulsante e *burbles* em desaceleração)
  - **4 Cil. Turbo** (2.0T com assobio de turbo)
  - **V10 F1** (agudo até 9000 RPM, caixa de 7 velocidades)
  - **EV Futurista** (turbina harmónica)
- **Caixa Virtual Automática ou Manual:** passagens de caixa com corte breve (*shift cut*) e *rev-match* nas reduções.
- **Simulador Integrado:** permite testar e afinar o som em casa sem estar ligado ao carro.
- **Driver Nissan Leaf ZE1 + Vgate iCar Pro 2S:**
  - Escuta passiva filtrada (`ATSP6`, `ATCF 080`, `ATCM 4FB`, `ATMA`) para alta fluidez ou modo alternado completo (`ATCRA`).
  - Comando integrado para desativar o *deep sleep* do iCar Pro 2S (`ATPP 0E SV 7A`).
  - Ecrã **CAN Debug** com sniffer ao vivo e descodificação dos frames em tempo real.

---

## Sinais CAR-CAN do Nissan Leaf ZE1 (OBD2 Pinos 6 e 14 • 500 kbps)

| CAN ID | Sinal | Fórmula / Bytes |
| :--- | :--- | :--- |
| `0x180` | Pedal do Acelerador | `Byte[5] * 0.5` (`0..100%`, `0xFF` ignorado) |
| `0x284` | Velocidade do Veículo | `((Byte[4] << 8) \| Byte[5]) * 0.01` (`km/h`, ajustável na app para `1/92`) |
| `0x292` | Pressão do Travão | `Byte[6]` (`0..100%`) |
| `0x421` | Posição da Alavanca | `(Byte[0] & 0xF8) >> 3` (`1=P, 2=R, 3=N, 4=D, 5=B/ECO`) |

---

## Nota sobre Latência de Áudio (AUX vs Bluetooth)

Para resposta imediata ao toque no pedal (**< 30 ms**), recomenda-se ligar o telemóvel à entrada **AUX** do infotainment do Leaf (diretamente ou via adaptador USB-C → jack 3.5 mm). A transmissão de áudio por **Bluetooth A2DP** para o rádio do carro introduz tipicamente 200–450 ms de atraso.

---

## Como Compilar

Requer **JDK 17+** (testado com OpenJDK 25) e Android SDK (`compileSdk 37`, `minSdk 26`).

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```

O APK de debug fica em:
`app/build/outputs/apk/debug/app-debug.apk`
