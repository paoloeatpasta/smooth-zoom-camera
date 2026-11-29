# Smooth Zoom Camera

App fotocamera pensata per Samsung Galaxy S24 Ultra (ma compatibile con qualsiasi
Android 8.0+ con Camera2) con un **zoom video fluido e azionabile con una mano**.

## Come si controlla lo zoom

Tre modi, tutti con la stessa rampa di zoom smorzata (niente scatti bruschi):

- **Pinch** con due dita sull'anteprima.
- **Slider verticale** sul bordo destro: trascina col pollice su/giu'. La scala e'
  logaritmica, cosi' a zoom bassi il controllo e' molto fine.
- **Trascinamento verticale** con un dito sull'anteprima (su = zoom in).

Il valore reale (`ZoomRamp.current`) viene avvicinato a quello richiesto un frame
alla volta con un fattore di smorzamento, e applicato a ogni frame sia in anteprima
sia durante la registrazione tramite `CONTROL_ZOOM_RATIO` (API 30+) o
`SCALER_CROP_REGION` sotto il 30. Lo zoom arriva fino al massimo zoom digitale
dichiarato dal sensore (`SCALER_AVAILABLE_MAX_DIGITAL_ZOOM`).

## Registrazione video — qualità massima

L'app usa le **API Camera2 di Android** (accesso diretto ai sensori tramite HAL)
e interrogando le capacita' del dispositivo ottiene il massimo da ogni sensore:

- Seleziona la fotocamera posteriore col **sensore più grande** (sul S24 Ultra il
  principale da 200 MP).
- Registra alla **risoluzione massima supportata dall'encoder** letta da
  `SCALER_STREAM_CONFIGURATION_MAP` per `MediaRecorder` (sul S24 Ultra: **8K @ 30fps**;
  dove il frame rate lo consente usa **60 fps**).
- Codec **HEVC (H.265)** se l'encoder lo supporta, altrimenti H.264; bitrate
  calcolato in base a risoluzione/fps (fino a ~200 Mbps) e audio AAC 48 kHz.
- **Stabilizzazione video (EIS)** e **autofocus continuo** attivati se disponibili.
- In alto a sinistra l'etichetta mostra la qualita' corrente (es. `3840×2160 @ 60fps · HEVC`).
- I video vanno in `Galleria → Movies/SmoothZoom`.
- Lo zoom resta fluido **durante** la registrazione, perche' la richiesta
  ripetuta include sempre lo zoom corrente e il doppio target (anteprima + encoder).
- Cronometro visibile durante la registrazione; pulsante per cambiare fotocamera
  (fronte/retro).

## Cambio camera / ottica (la parte migliore)

- **Zoom continuo multi-ottica**: le lenti posteriori vengono enumerate via Camera2
  (`LENS_INFO_AVAILABLE_FOCAL_LENGTHS`) e ordinate per lunghezza focale. Lo zoom
  e' un valore "equivalente" continuo (0.6× … 100×): quando attraversa la soglia
  di una lente, l'app passa a quella camera fisica mantenendo lo zoom, cosi' non si
  vede alcun salto. La rampa smorzata continua ad animare il valore durante il cambio.
- **Funziona anche durante la registrazione**: la superficie di `MediaRecorder` e'
  indipendente dalla camera, quindi cambiando ottica a recording in corso il video
  resta un unico file (con una brevissima pausa nel cambio). Le ottiche non possono
  essere aperte insieme via Camera2, quindi il cambio istantaneo perfetto non e'
  ottenibile: questa e' la soluzione migliore possibile con le API standard.
- **Chip rapidi** sopra il pulsante di registrazione (0.6×, 1×, 3×, 5×): toccando
  un chip si salta subito a quella ottica.
- **Toggle fronte/retro** con il pulsante a sinistra (se stai registrando, la
  registrazione viene fermata prima del cambio, perche' l'orientamento del video
  andrebbe ricalcolato).

> Nota: 8K genera file enormi (~1 GB/min). Se preferisci 4K60 modifica
> `chooseVideoSize()` per filtrare le dimensioni sotto i 4K.

## Build e installazione

1. Apri la cartella `smooth-zoom-camera` in **Android Studio** (oppure
   `./gradlew assembleDebug` da riga di comando con JDK 17 e Android SDK installati).
2. Collega il Galaxy S24 Ultra con USB debugging attivo e premi Run, oppure:
   ```
   adb install app/build/outputs/apk/debug/app-debug.apk
   ```
3. Al primo avvio concedi i permessi **Fotocamera** e **Microfono**.

## Struttura

- `MainActivity.kt` — gestione Camera2, gesti, registrazione MediaRecorder.
- `ZoomRamp.kt` — rampa di zoom smorzata (il "trucco" per lo zoom fluido).
- `ZoomSliderView.kt` — slider verticale a una mano con scala logaritmica.

## Note

- Lo zoom e' digitale (crop del sensore): oltre il limite ottico dell'obiettivo
  la qualita' diminuisce, come in tutte le app. Il salto tra obiettivi diversi
  (0.6x/1x/5x) non e' gestito: l'app usa una singola ottica con zoom digitale
  continuo fino al massimo supportato.
- Richiede solo i permessi CAMERA e RECORD_AUDIO: i video vanno su MediaStore,
  quindi nessun permesso di archiviazione.
