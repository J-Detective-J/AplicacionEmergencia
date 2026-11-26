# Chat de Emergencia — Documentación de uso

Aplicación Android (Kotlin) de mensajería **sin internet, sin SIM y sin servidor**.
Los teléfonos que tengan la app instalada y estén cerca se descubren y se conectan
automáticamente, formando una red descentralizada por la que viajan
mensajes de texto y fotos. Pensada para sismos, tornados y otras emergencias sin señal.

---

## 1. Requisitos

| Requisito | Detalle |
|---|---|
| Android | 7.0 (API 24) o superior |
| Servicios | Google Play Services instalado |
| Hardware | Wi-Fi y Bluetooth (pueden estar sin conectar a ninguna red) |
| Ajustes | Wi-Fi, Bluetooth y Ubicación **activados** |
| Permisos | Ubicación (aproximada o precisa) y Dispositivos cercanos; se piden al abrir |
| Dependencias | `com.google.android.gms:play-services-nearby`, `androidx.recyclerview:recyclerview` |

> La ubicación se pide porque Android la exige para descubrir dispositivos cercanos.
> La app no usa GPS ni envía tu ubicación.

## 2. Instalación y compilación

1. Proyecto **Empty Views Activity** (Kotlin), paquete `com.example.emergenciachat`, minSdk 24.
2. En `app/build.gradle.kts` → `dependencies`:
   ```kotlin
   implementation("com.google.android.gms:play-services-nearby:19.3.0")
   implementation("androidx.recyclerview:recyclerview:1.3.2")
   ```
3. Copiar `MainActivity.kt` (con la primera línea `package` igual a la de tu proyecto),
   `AndroidManifest.xml` (`app/src/main/`), `activity_main.xml` (`res/layout/`) y
   `file_paths.xml` (`res/xml/`; crea la carpeta `xml` si no existe). Este último es necesario
   para la cámara.
4. Conectar teléfonos físicos con depuración USB y pulsar **Run** (el emulador no sirve).

## 3. Uso

1. **Primera vez:** escribe tu nombre y acepta los permisos.
2. **Conexión:** la cabecera dice *Buscando dispositivos cercanos…* y pasa a
   *Conectado a N: nombres* cuando encuentra a otros. No hay que emparejar nada.
3. **Escribir:** campo de texto + **Enviar**.
4. **Botones rápidos:** **AYUDA** y **HERIDOS** (se resaltan en rojo en los demás) y **ESTOY BIEN**.
5. **Fotos:** botón **Foto** → *Tomar foto con la cámara* o *Elegir de la galería*. Se comprime
   sola (máx. 640 px, ~120 KB). La cámara se abre con la app de cámara del teléfono, por eso la
   app no necesita el permiso CAMERA.
6. **Estado de entrega:** toca un mensaje para ver a quién se envió (y la foto en grande).
7. **Menú del mensaje:** mantén pulsado un mensaje → copiar texto, ver estado de entrega,
   bloquear/desbloquear al remitente, o eliminarlo de este teléfono.
8. **Avisos:** al llegar un mensaje nuevo suena y vibra; las alertas (AYUDA / HERIDOS) suenan
   como alarma y vibran más fuerte. El historial antiguo que llega al conectarse no avisa.
9. **Ajustes:** botón **AJUSTES** → nombre, código de sala privada y borrar historial.
10. **Monitor:** botón **MONITOR** en la cabecera (ver sección 6).

### Seguridad

| Protección | Cómo funciona |
|---|---|
| **Enlace cifrado** | Nearby Connections cifra cada conexión entre dos teléfonos. |
| **Sala privada** | Si defines un código (mín. 6 caracteres), la clave se deriva con PBKDF2-HMAC-SHA256 (20 000 iteraciones). Mensajes y fotos se cifran con **AES-256-GCM**: nadie sin el código puede leerlos ni alterarlos sin que se detecte. |
| **Aislamiento** | Cada sala usa un identificador de servicio distinto en el radio: solo se conectan entre sí los teléfonos con el mismo código. |
| **Sin texto plano en salas privadas** | Un mensaje sin cifrar o con firma inválida se rechaza (evita inyecciones). |
| **Validación** | Se limitan longitud de texto, nombre, tamaño de fotos (trozos y dimensiones), saltos (TTL) y horas futuras. |
| **Anti-spam** | Se descarta lo que un vecino envíe por encima de 600 mensajes cada 10 s. |
| **Bloqueo** | Puedes ocultar a un usuario; la red sigue reenviando sus mensajes para no romper la malla. |
| **Privacidad local** | La copia de seguridad en la nube está desactivada; la cámara usa un archivo temporal que se borra tras enviar. |

**Sala pública** (código vacío): sin cifrado; cualquiera con la app puede leer. Es lo más útil en
una emergencia abierta, y se avisa en la cabecera ("Sala pública (sin cifrar)").

**Límites de la seguridad actual (importante):**
- Todos los miembros de una sala comparten la misma clave: cualquiera puede leer todo y
  **suplantar el nombre de otro**. No hay identidad verificada por usuario.
- No hay *forward secrecy*: si se filtra el código, se pueden descifrar mensajes capturados.
- Un código corto o fácil de adivinar se puede romper por fuerza bruta; usa uno largo.
- El historial se guarda **sin cifrar** en el almacenamiento privado de la app.
- Visibles aunque la sala sea privada: tamaños, tiempos, saltos (TTL), el id de dispositivo del
  remitente y los ids de mensaje.
- Las salas están aisladas: un teléfono de una sala privada no puede reenviar mensajes de otra
  sala ni de la pública.

Los mensajes se guardan en el teléfono (últimos 300). Si escribes sin nadie cerca, el mensaje
se entrega solo cuando se conecte otro dispositivo.

## 4. Arquitectura

```
 Teléfono A ──── Teléfono B ──── Teléfono C
   (A y C no se ven; B reenvía)
```

- **Transporte:** Google *Nearby Connections*, estrategia `P2P_CLUSTER` (M-a-N). Elige solo
  entre Wi-Fi Direct, Bluetooth y BLE; no requiere internet.
- **Descentralizada:** todos anuncian y buscan a la vez; no hay servidor ni coordinador.
  Para evitar conexiones dobles, inicia la conexión el de `id` menor y el otro reintenta a los 4 s.
- **Reenvío (flooding con TTL):** cada mensaje tiene un `id` único y un TTL de 20 saltos.
  Quien lo recibe por primera vez lo muestra y lo reenvía a sus otros vecinos con TTL−1.
  Los ya vistos se descartan (sin bucles).
- **Almacenar y reenviar (store-and-forward):** los mensajes se guardan en disco. Al
  conectarse dos teléfonos intercambian la lista de `id` que tienen (`HAVE`) y se envían
  lo que le falta al otro. Se repite cada 45 s.
- **Fotos:** se comprimen, se dividen en trozos de 18 KB (límite de Nearby: 32 KB por envío)
  y viajan como mensajes normales; el receptor la muestra al completar todos los trozos.
- **Tolerancia a fallos:** reintentos automáticos de conexión y de arranque del radio,
  sincronización periódica, y persistencia local.

### Escalabilidad: de 2 a 20 teléfonos

Si todos se conectaran con todos, un grupo de 20 teléfonos cercanos saturaría el radio
(Bluetooth/BLE sostienen en la práctica unas 3–4 conexiones a la vez). Por eso:

- Cada teléfono mantiene **como máximo `MAX_PEERS` (4) conexiones**; rechaza las que sobran.
- Las primeras 3 ranuras se aceptan libremente; la **última se reserva para "puentes"**:
  solo se usa con un dispositivo que no esté ya en mi vecindad de 2 saltos (los vecinos se
  anuncian mutuamente sus vecinos con el mensaje `n`). Así los grupos no se cierran sobre sí
  mismos y la red permanece conectada.
- Cada 20 s se revisan los dispositivos vistos sin conectar, por si hay ranura libre o aparece un puente.
- Con 2 o 3 teléfonos el límite nunca se alcanza: todos se conectan entre sí.
- El TTL de 20 permite que un mensaje cruce una cadena de hasta 20 teléfonos.
- Los mensajes siguen propagándose por reenvío; lo que no llegue de inmediato se
  recupera con la sincronización periódica.

> No se ha probado con 20 teléfonos reales. Si la red es inestable, baja `MAX_PEERS` a 3.
> Las fotos son lo más pesado: se reenvían por toda la malla; con muchos teléfonos conviene
> reducir `PHOTO_MAX_BYTES`.

## 5. Protocolo de mensajes (para desarrolladores)

Cada envío es un `Payload` de bytes con un JSON UTF-8. El campo `k` indica el tipo.

| `k` | Nombre | Campos | Descripción |
|---|---|---|---|
| `m` | Mensaje | `i` id, `ttl`, `pc` trozos de foto; en sala pública además `u` id dispositivo, `s` remitente, `t` texto, `ts` hora (ms), `sos`; en sala privada `e`=1 y `x` (Base64 de AES-GCM con `u`,`s`,`t`,`ts`,`sos`) | `pc`=0 → texto; `pc`>0 → encabezado de foto |
| `c` | Trozo de foto | `i` id del mensaje, `n` índice, `ttl`, `d` datos en Base64 | Se reensambla cuando llegan los `pc` trozos; en sala privada los datos son la foto cifrada |
| `h` | Tengo | `ids` lista de ids de mensajes que el emisor posee | El receptor responde con los que falten |
| `p` | Ping | `t` marca de tiempo local | Medición de latencia |
| `o` | Pong | `t` (el mismo del ping) | RTT = ahora − `t` |
| `n` | Vecinos | `ids` lista de ids cortos de mis vecinos directos | Permite elegir conexiones "puente" |

Parámetros ajustables (constantes en `MainActivity.companion`):

| Constante | Valor | Efecto |
|---|---|---|
| `MAX_TTL` | 20 | Saltos máximos por mensaje |
| `MAX_PEERS` | 4 | Conexiones simultáneas por teléfono |
| `RECONSIDER_MS` | 20 000 | Periodo con que se revisan dispositivos vistos sin conectar |
| `MAX_STORED` | 300 | Mensajes guardados por teléfono |
| `SYNC_MS` | 45 000 | Periodo de sincronización |
| `PING_MS` | 10 000 | Periodo de medición de latencia |
| `PHOTO_CHUNK` | 18 000 | Bytes de foto por trozo |
| `PHOTO_MAX_SIDE` / `PHOTO_MAX_BYTES` | 640 / 120 000 | Tamaño de las fotos enviadas |
| `MAX_TEXT` | 500 | Longitud máxima de un mensaje |
| `MAX_PHOTO_CHUNKS` | 12 | Trozos máximos por foto |
| `RATE_MAX` / `RATE_WINDOW_MS` | 600 / 10 000 | Límite anti-spam por vecino |

## 6. Monitor de la red

Botón **MONITOR** → ventana con datos en vivo (**Actualizar** para refrescar):

- **Resumen:** tiempo activo, **disponibilidad** (% del tiempo con al menos un vecino),
  conexiones/desconexiones y **tiempo de recuperación** tras quedar aislado.
- **Mensajes:** enviados, recibidos, reenviados, duplicados descartados y **saltos** recorridos
  (promedio e histograma).
- **Tráfico:** KB enviados y recibidos.
- **Latencia:** ping/pong cada 10 s con cada vecino directo: último, promedio, mínimo, máximo,
  respuestas/enviados.
- **Eventos:** conexiones y desconexiones con hora.

**Exportar CSV** abre el menú de compartir (WhatsApp, correo, Drive…) con todos los datos
para analizarlos en una hoja de cálculo.

> Nota: los saltos se calculan con el TTL recibido. Los mensajes reenviados por sincronización
> se reinician con TTL máximo, así que cuentan como 1 salto.

## 7. Guía para experimentos

Usa el Monitor y el CSV de cada teléfono. Reinicia la app (o limpia datos) entre pruebas.

| Experimento | Cómo hacerlo | Qué mirar |
|---|---|---|
| **E1. Latencia vs distancia** | 2 teléfonos a 1, 5, 10, 20 m | Latencia prom/mín/máx |
| **E2. Saltos** | Cadena A–B–C (A y C fuera de alcance entre sí) | Saltos prom, tiempo hasta que C ve el mensaje |
| **E3. Escalabilidad** | 2, 3, 4, 5 teléfonos juntos; mismo número de mensajes | Tráfico, duplicados, reenviados, latencia |
| **E4. Disponibilidad** | Dejar la red 10 min; apagar/encender el Bluetooth de un teléfono | Disponibilidad %, desconexiones |
| **E5. Tolerancia a fallos** | Apagar el teléfono intermedio B y volver a encenderlo | Tiempo de recuperación, mensajes entregados tras reconectar |
| **E6. Fotos** | Foto de 1, 2 saltos; distintas distancias | Tiempo de llegada, tráfico |

Plantilla de resultados (copiar a una hoja de cálculo):

| Prueba | Nº teléfonos | Distancia/saltos | Latencia prom (ms) | Disponibilidad (%) | Duplicados | Observaciones |
|---|---|---|---|---|---|---|
|  |  |  |  |  |  |  |

## 8. Limitaciones conocidas

- Requiere Google Play Services (no funciona en teléfonos sin ellos).
- Con la app en segundo plano o pantalla bloqueada, Android puede cortar las conexiones
  (la pantalla se mantiene encendida mientras la app está abierta).
- La sala pública no está cifrada y las salas privadas comparten una sola clave (ver *Seguridad*).
- Entrega eventual: un mensaje llega a quien, en algún momento, se conecte a un teléfono que lo tenga.
- El orden se basa en el reloj de cada teléfono.
- Android limita las conexiones simultáneas por teléfono (unas pocas); en redes grandes los
  nodos centrales pueden saturarse.
- Las fotos tardan más cuanto menos ancho de banda ofrezca el medio elegido por Nearby.

