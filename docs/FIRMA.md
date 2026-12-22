# Firmar la versión release

Android solo deja actualizar una app si la versión nueva lleva **la misma firma** que la instalada. Por eso la versión release se firma con una clave tuya, siempre la misma, y no con la de depuración de cada PC.

## Si ya tienes la app instalada

> **⚠️ Al cambiar de firma hay que desinstalar la app, y eso borra todos los mundos.** También borra lo que hayas exportado con la propia app, porque lo guarda en su carpeta (`Android/data/dev.jowy05.jscraft/files/exports`).

Antes de desinstalar, con cada servidor:

1. Detén el servidor.
2. Descarga **Servidor completo (.zip)** desde el panel web local, en el navegador de un PC. O usa **Ajustes → Copias y migración → Exportar servidor completo** y **copia el `.zip` fuera de la carpeta de la app**, por ejemplo al PC. Desde la `0.6.0` vale también **Guardar copia fuera de la app**, en esa misma pantalla: ya lo deja en otra carpeta.
3. Comprueba que el `.zip` está fuera del móvil y que se abre.

Después desinstala, instala la versión nueva y recupera cada uno con **Importar servidor completo (.zip)**, en los ajustes de la app.

## Crear la clave (una sola vez)

En PowerShell, fuera de la carpeta del proyecto:

```powershell
mkdir "$HOME\claves"
& 'C:\Program Files\Java\jdk-21\bin\keytool.exe' -genkeypair -v -storetype PKCS12 -keystore "$HOME\claves\jscraft-release.jks" -alias jscraft -keyalg RSA -keysize 4096 -validity 10000
```

Pide una contraseña y unos datos (nombre, ciudad…) que puedes dejar en blanco. Al final hay que confirmar escribiendo `si` o `yes`, según el idioma.

**Guarda una copia del archivo y de la contraseña en un lugar seguro.** Si los pierdes, no podrás publicar actualizaciones y tocará desinstalar otra vez. No los subas nunca a Git ni los mandes por chat.

## Decirle a Gradle dónde está

**En tu PC**, crea `keystore.properties` en la raíz del proyecto. Git lo ignora:

```properties
storeFile=C:/Users/TU_USUARIO/claves/jscraft-release.jks
storePassword=TU_CONTRASEÑA
keyAlias=jscraft
```

Usa `/` en la ruta, no `\`. Si la contraseña lleva `\`, escríbela doble (`\\`). Guarda el archivo en UTF-8.

**O con variables de entorno**, que mandan sobre el archivo:

| Variable | En `keystore.properties` | Qué es |
|---|---|---|
| `JSCRAFT_KEYSTORE_FILE` | `storeFile` | Ruta del archivo de la clave |
| `JSCRAFT_KEYSTORE_PASSWORD` | `storePassword` | Su contraseña |
| `JSCRAFT_KEY_ALIAS` | `keyAlias` | `jscraft`, si usaste la orden de arriba |
| `JSCRAFT_KEY_PASSWORD` | `keyPassword` | Solo si la clave tiene una contraseña distinta |

## Compilar y comprobar

```powershell
.\gradlew.bat assembleRelease
& (Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\build-tools\*\apksigner.bat" | Select-Object -Last 1) verify --print-certs app\build\outputs\apk\release\app-release.apk
```

La segunda orden enseña la huella SHA-256 de la firma. Tiene que ser siempre la misma.

| Situación | Qué pasa |
|---|---|
| Clave bien puesta | Sale `app-release.apk`, firmada con ella |
| Sin clave | Avisa y sale `app-release-unsigned.apk`, que no se puede instalar |
| Falta un dato o no existe el archivo | `assembleRelease` se para y dice qué falta |

`assembleDebug`, las pruebas y Lint no necesitan clave. Pero llevan otra firma: la versión de debug y la release ya no se pueden instalar una encima de la otra.
