# EV Motor — Simulador de Motor para Nissan Leaf ZE1

Aplicação Android (Kotlin + Jetpack Compose) que transforma um veículo elétrico num carro com som de motor multi-sample (nível jogo de corrida) e caixa de velocidades virtual em tempo real, lendo **velocidade**, **posição do pedal do acelerador**, **travão** e **alavanca** diretamente do barramento **CAR-CAN** de um **Nissan Leaf ZE1** através de um adaptador OBD2 Bluetooth **Vgate iCar Pro 2S**.

---

## Funcionalidades

- **Motor de Áudio Multi-Sample Estéreo DSP v3 (On-Load / Off-Load):**
  - Mistura contínua por faixas de RPM com *crossfade* de potência constante (`cos / sin`), normalização RMS por banda, *overlap-add* sem cliques nos loops e interpolação cúbica de Hermite a 44.1 kHz.
  - **DSP estilo jogo de corrida:** EQ Low-Shelf de graves de escape (95 Hz), filtro dinâmico ressonante da borboleta de admissão, arranque com motor de arranque (*starter crank* + *cold-start flare*), *DSG upshift bang*, *pops & bangs* multi-estalido e *reverb* estéreo de cabine/escape.
  - **Modos de Escape (`Normal` / `Sport` / `Race`):** ajusta corpo grave, abertura de admissão, agressividade das passagens e *pops & bangs*.
  - **GT Sport PRO (embutido):** 32 ficheiros reais a 16-bit separados em **On-Load** (escape) + **Off-Load** (admissão/motor) + *one-shots* de abertura de borboleta, corte no *redline* e *burble* real.
  - **EV Futurista** (turbina harmónica leve).
  - **Importador de Sound Packs (`.zip`):** importa qualquer pack personalizado de loops `.wav` de 16-bit (incluindo bancos gerados com o *Engine Simulator*) diretamente no telemóvel.
- **Cockpit com Conta-Rotações Dinâmico:** RPM virtuais, mudança atual (`P / R / N / 1..6`), velocidade, barra de acelerador, travão e pressão de turbo.
- **Caixa Virtual Automática ou Manual:** passagens de caixa com corte breve (*shift cut*) e *rev-match* nas reduções.
- **3 Modos de Telemetria:**
  - **Simulador:** pedais no ecrã para testar em casa sem estar ligado ao carro.
  - **Sensores (GPS + Acelerómetro 100 Hz):** funciona em **qualquer EV sem OBD2**! Funde a força G longitudinal a 100 Hz com correção GPS a 1 Hz, filtro anti-lombas/curvas, *ZUPT* nos semáforos e botão **"Calibrar Frente"**.
  - **OBD2 Leaf ZE1 (+ Fusão Híbrida opcional):** usa por defeito **polling ativo UDS Mode 22 (`0x797 → 0x79A`)** compatível com o gateway OBD2 do Leaf ZE1 (velocidade, potência/pedal, travagem regenerativa e alavanca), mais modos passivos e fusão opcional com o acelerómetro.

---

## Como criar e importar um Sound Pack personalizado (`.zip`)

Podes importar um `.zip` diretamente no botão **Importar .zip** no Cockpit:
1. **Automático (sem `pack.json`):** coloca ficheiros `.wav` com a RPM no nome, por exemplo:
   - `on/1200.wav`, `on/2500.wav`, `on/5000.wav` (aceleração / escape)
   - `off/1200.wav`, `off/2500.wav`, `off/5000.wav` (desaceleração / admissão — opcional)
   - `throttle_open.wav`, `redline.wav` (opcionais)
2. **Com `pack.json`:** inclui um manifesto JSON com `name`, `idleRpm`, `redlineRpm`, `onLoad`, `offLoad`, `gearRatios`, etc. (podes exportar bancos gratuitos no PC usando o *Engine Simulator* + `engine-sim-unity-audio`).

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
