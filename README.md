# RTK Campo

App Android para levantar puntos con cota usando dos teléfonos: uno queda fijo como **estación base** y el otro recorre el terreno como **rover**. La misma app cumple ambos roles. El rover detecta la estación en la red local, calcula su posición relativa a ella y exporta el levantamiento a KMZ con superficie y curvas de nivel.

![Pantalla de inicio](docs/captura-inicio.png)

## Estado y límites reales

Esto es un proyecto personal y experimental. La precisión depende por completo de lo que entregue el receptor GNSS de cada teléfono:

- **Fase portadora en ambos teléfonos:** el motor calcula solución flotante y fija. En pruebas con satélites simulados sobre efemérides reales llega a fijo con menos de 2 cm de error. No está validado en terreno con dos teléfonos que entreguen fase.
- **Sin fase portadora en alguno de los dos:** solo DGPS de código. Medido con un Galaxy S26 Ultra (no entrega fase) y un Redmi Note 14 Pro 5G, bajo techo: unos ±3 m en horizontal y ±5 m en vertical. No sirve para cotas finas.
- **Suavizado Doppler:** está implementado pero apagado. Con mediciones reales empeoró la cota respecto de no usarlo.

Para topografía con precisión de centímetros se necesitan receptores RTK externos; la app todavía no los admite.

## Qué hace

- **Estación:** promedia su posición, se anuncia por DNS-SD y transmite sus mediciones GNSS crudas por TCP. Sigue activa con la pantalla apagada.
- **Rover:** descubre estaciones en la misma Wi-Fi o hotspot (o se conecta por IP), muestra el estado de la solución (DGPS, flotante, fijo) y marca puntos promediando 3 a 30 segundos.
- **Proyectos:** cada levantamiento guarda sus puntos, su cota de base y la base usada.
- **Mapa:** OpenStreetMap con los puntos, la superficie coloreada por cota y las curvas de nivel. La base ve en vivo los puntos y la posición del rover.
- **Exportación:** KMZ (puntos, superficie triangulada, curvas de nivel) con un CSV dentro.

## Cómo funciona

1. Cada teléfono lee mediciones crudas (`GnssMeasurement`): pseudodistancia, fase portadora y Doppler de GPS, Galileo y BeiDou.
2. La base envía sus mediciones al rover una vez por segundo.
3. El rover forma dobles diferencias de código y fase y las pasa por un filtro de Kalman (solución flotante).
4. Si la geometría viene de efemérides, intenta resolver las ambigüedades enteras con LAMBDA (solución fija).
5. Las efemérides de difusión se descargan del servicio IGS de BKG. Sin internet se usa el azimut y la elevación que da el receptor, modo aproximado que no llega a fijo.

## Requisitos

- Android 12 (API 31) o superior en ambos teléfonos.
- Permiso de ubicación precisa.
- Ambos teléfonos en la misma red local.
- Internet en el rover unos segundos al inicio, para las efemérides y el fondo del mapa.

## Compilar

Necesita JDK 17 y el SDK de Android (compileSdk 36).

```bash
./gradlew :app:assembleDebug
```

El APK queda en `app/build/outputs/apk/debug/`. La variante `release` produce un APK reducido (unos 3 MB) firmado con la llave de depuración, pensado para compartir entre teléfonos propios, no para publicar en una tienda.

## Pruebas

```bash
./gradlew :app:testDebugUnitTest
```

Las pruebas del dominio no necesitan teléfono: simulan satélites a partir de un archivo real de efemérides y verifican el motor RTK, LAMBDA, el protocolo de enlace y el KMZ.

`ReplayTest` repite el cálculo sobre mediciones grabadas de dos teléfonos. Para grabarlas, la estación sirve su flujo en el puerto 47800 y el rover expone el suyo en el 47801:

```bash
./gradlew :app:testDebugUnitTest -DreplayDir=/ruta/con/base.txt-y-rover.txt --tests '*ReplayTest*'
```

## Estructura

```
app/src/main/java/cl/campo/rtk/
├── domain/          Kotlin puro, sin Android: motor RTK, efemérides, LAMBDA,
│                    geodesia, protocolo, enlace TCP, superficie y KMZ
├── data/            Adaptadores Android: GNSS crudo, DNS-SD, efemérides, proyectos
├── ui/              Pantallas Compose (Material 3)
├── RtkController.kt Orquesta adaptadores y motor; expone un único estado
├── RtkService.kt    Servicio en primer plano
└── MainActivity.kt
```

El dominio no depende de la plataforma (puertos y adaptadores), por eso se prueba en la JVM.

## Automatización por adb

Con el permiso de ubicación ya concedido, la app puede arrancar en un rol sin tocar la pantalla:

```bash
adb shell am start -S -n cl.campo.rtk/.MainActivity --es role base
adb shell am start -S -n cl.campo.rtk/.MainActivity --es role rover --es host 192.168.1.20
```

## Seguridad

El enlace entre teléfonos es TCP en texto plano y sin autenticación, y el rover expone sus mediciones crudas en un puerto de diagnóstico. Úsala solo en redes de confianza.

## Datos y componentes de terceros

- Efemérides de difusión: IGS, distribuidas por BKG (`igs.bkg.bund.de`). El archivo de muestra en `app/src/test/resources` viene de ahí.
- Mapa: © colaboradores de OpenStreetMap, mostrado con osmdroid.
- LAMBDA / MLAMBDA: Teunissen (1995); Chang, Yang y Zhou (2005).

## Licencia

MIT + NO CLAUDE (MITNC-1.0). Ver [LICENSE](LICENSE).
