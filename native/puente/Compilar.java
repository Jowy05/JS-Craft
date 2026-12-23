import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Compila el puente contra los jars oficiales y lo deja en los assets de la app. Solo hace falta un JDK 25:
 *
 *   java native/puente/Compilar.java               compila
 *   java native/puente/Compilar.java --pruebas     compila y pasa las pruebas que no necesitan un servidor
 *   java native/puente/Compilar.java --comprobar   dice si el jar de los assets sale de este código, sin cambiarlo
 *   java native/puente/Compilar.java --servidor=<carpeta con Fabric instalado> [--jugadores=<loadbot>] [--largo] [--solo=<parte>]
 *                                                  lo prueba dentro de un servidor de verdad (sobre una copia). Partes:
 *                                                  principal, arranque, malos y, con --largo, paradas y automaticas
 *
 * Con la misma versión del JDK, el jar sale siempre igual byte a byte. Los archivos de Mojang y de Fabric se
 * descargan una vez a `trabajo/`, que no se sube al repositorio, y se comprueban con las huellas de aquí abajo.
 */
class Compilar {
    record Descarga(String url, String algoritmo, String huella) {
    }

    // Para otra versión: la dirección y el SHA-1 salen de https://piston-meta.mojang.com/mc/game/version_manifest_v2.json
    static final Descarga MINECRAFT = new Descarga(
        "https://piston-data.mojang.com/v1/objects/20079a472e74225dc17f924ae69eb7710b372f58/server.jar",
        "SHA-1", "20079a472e74225dc17f924ae69eb7710b372f58");
    static final Descarga FABRIC = new Descarga(
        "https://maven.fabricmc.net/net/fabricmc/fabric-loader/0.20.1/fabric-loader-0.20.1.jar",
        "SHA-256", "d0c5a082e07410aaff9de7ab196aa6b4236002870f9ba3ad5c1260fcce5110ad");

    static final Path AQUI = carpeta();
    static final Path TRABAJO = AQUI.resolve("trabajo");
    static final Path SALIDA = AQUI.resolve("../../app/src/main/assets/puente.jar").normalize();
    static final LocalDateTime FECHA = LocalDateTime.of(2026, 1, 1, 0, 0);

    public static void main(String[] args) throws Exception {
        List<String> opciones = List.of(args);
        String servidor = valor(opciones, "--servidor=");
        String jugadores = valor(opciones, "--jugadores=");
        for (String opcion : opciones) {
            if (!List.of("--pruebas", "--comprobar", "--largo").contains(opcion) && !opcion.matches("--(servidor|jugadores|solo)=.+")) {
                throw new IllegalArgumentException("No conozco " + opcion);
            }
        }
        if (Runtime.version().feature() < 25) throw new IllegalStateException("Hace falta un JDK 25 y este es " + Runtime.version());

        String librerias = librerias();
        Path clases = compilar(AQUI.resolve("src"), "clases", librerias);
        byte[] jar = empaquetar(clases);
        System.out.println("puente.jar: " + jar.length + " bytes, SHA-256 " + huella("SHA-256", jar));

        if (opciones.contains("--pruebas")) probar(clases, librerias, "Pruebas");
        if (!servidor.isEmpty()) {
            Path puente = Files.write(TRABAJO.resolve("puente-en-pruebas.jar"), jar);
            probar(clases, librerias, "ServidorReal", Path.of(servidor).toAbsolutePath().toString(), puente.toString(),
                jugadores.isEmpty() ? "" : Path.of(jugadores).toAbsolutePath().toString(), String.valueOf(opciones.contains("--largo")), valor(opciones, "--solo="));
        }
        if (opciones.contains("--comprobar")) {
            if (!Arrays.equals(jar, Files.readAllBytes(SALIDA))) throw new IllegalStateException(SALIDA + " no sale de este código: vuelve a compilar");
            System.out.println("El de los assets es el mismo");
        } else {
            Files.createDirectories(SALIDA.getParent());
            Files.write(SALIDA, jar);
            System.out.println("Listo en " + SALIDA);
        }
    }

    /** Minecraft lleva sus librerías dentro del jar del servidor, con la huella de cada una. */
    static String librerias() throws Exception {
        Path servidor = descargar(MINECRAFT, "server.jar");
        List<Path> jars = new ArrayList<>(List.of(descargar(FABRIC, "fabric-loader.jar")));
        try (ZipFile zip = new ZipFile(servidor.toFile())) {
            for (String lista : List.of("versions", "libraries")) {
                String texto = new String(leer(zip, "META-INF/" + lista + ".list"), StandardCharsets.UTF_8);
                for (String linea : texto.lines().toList()) {
                    String[] partes = linea.split("\t");
                    Path jar = TRABAJO.resolve("libs").resolve(partes[2].substring(partes[2].lastIndexOf('/') + 1));
                    if (!esta(jar, "SHA-256", partes[0])) guardar(jar, leer(zip, "META-INF/" + lista + "/" + partes[2]), "SHA-256", partes[0]);
                    jars.add(jar);
                }
            }
        }
        return jars.stream().map(Path::toString).collect(Collectors.joining(System.getProperty("path.separator")));
    }

    static Path descargar(Descarga que, String nombre) throws Exception {
        Path destino = TRABAJO.resolve(nombre);
        if (esta(destino, que.algoritmo, que.huella)) return destino;
        System.out.println("Descargando " + que.url);
        try (HttpClient cliente = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build()) {
            HttpRequest peticion = HttpRequest.newBuilder(URI.create(que.url)).timeout(Duration.ofMinutes(10)).build();
            HttpResponse<byte[]> respuesta = cliente.send(peticion, HttpResponse.BodyHandlers.ofByteArray());
            if (respuesta.statusCode() != 200) throw new IOException(que.url + ": " + respuesta.statusCode());
            guardar(destino, respuesta.body(), que.algoritmo, que.huella);
        }
        return destino;
    }

    static void guardar(Path destino, byte[] datos, String algoritmo, String huella) throws Exception {
        if (!huella(algoritmo, datos).equals(huella)) throw new IOException("No coincide la huella de " + destino.getFileName());
        Files.createDirectories(destino.getParent());
        Path temporal = destino.resolveSibling(destino.getFileName() + ".tmp");
        Files.write(temporal, datos);
        Files.move(temporal, destino, StandardCopyOption.REPLACE_EXISTING);
    }

    static boolean esta(Path archivo, String algoritmo, String huella) throws Exception {
        return Files.exists(archivo) && huella(algoritmo, Files.readAllBytes(archivo)).equals(huella);
    }

    static byte[] leer(ZipFile zip, String nombre) throws IOException {
        try (InputStream entrada = zip.getInputStream(zip.getEntry(nombre))) {
            return entrada.readAllBytes();
        }
    }

    static String huella(String algoritmo, byte[] datos) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance(algoritmo).digest(datos));
    }

    static Path compilar(Path fuentes, String nombre, String rutas) throws IOException {
        Path clases = TRABAJO.resolve(nombre);
        vaciar(clases);
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        try (Stream<Path> archivos = Files.walk(fuentes); StandardJavaFileManager gestor = javac.getStandardFileManager(null, null, null)) {
            List<Path> codigo = archivos.filter(archivo -> archivo.toString().endsWith(".java")).sorted().toList();
            List<String> opciones = List.of("--release", "25", "-encoding", "UTF-8", "-proc:none", "-implicit:none",
                "-Xlint:all,-classfile,-serial", "-Werror", "-g:source,lines", "-cp", rutas, "-d", clases.toString());
            if (!javac.getTask(null, gestor, null, opciones, null, gestor.getJavaFileObjectsFromPaths(codigo)).call()) {
                throw new IllegalStateException("No compila");
            }
        }
        return clases;
    }

    /** Sin comprimir (ya lo hace la APK), en orden y con la fecha fija: así el mismo código da siempre el mismo jar. */
    static byte[] empaquetar(Path clases) throws IOException {
        TreeMap<String, byte[]> entradas = new TreeMap<>();
        entradas.put("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nFabric-Mapping-Namespace: official\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        entradas.put("fabric.mod.json", Files.readString(AQUI.resolve("src/fabric.mod.json")).replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8));
        try (Stream<Path> archivos = Files.walk(clases)) {
            for (Path archivo : archivos.filter(Files::isRegularFile).toList()) {
                entradas.put(clases.relativize(archivo).toString().replace('\\', '/'), Files.readAllBytes(archivo));
            }
        }
        var salida = new java.io.ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(salida)) {
            for (var entrada : entradas.entrySet()) {
                ZipEntry cabecera = new ZipEntry(entrada.getKey());
                CRC32 crc = new CRC32();
                crc.update(entrada.getValue());
                cabecera.setMethod(ZipEntry.STORED);
                cabecera.setSize(entrada.getValue().length);
                cabecera.setCrc(crc.getValue());
                cabecera.setTimeLocal(FECHA);
                zip.putNextEntry(cabecera);
                zip.write(entrada.getValue());
                zip.closeEntry();
            }
        }
        return salida.toByteArray();
    }

    static String valor(List<String> opciones, String nombre) {
        return opciones.stream().filter(opcion -> opcion.startsWith(nombre)).map(opcion -> opcion.substring(nombre.length())).findFirst().orElse("");
    }

    static void probar(Path clases, String librerias, String cual, String... args) throws Exception {
        String rutas = clases + System.getProperty("path.separator") + librerias;
        Path pruebas = compilar(AQUI.resolve("pruebas"), "clases-pruebas", rutas);
        Path carpeta = TRABAJO.resolve("carpeta-pruebas");
        vaciar(carpeta);
        List<String> orden = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx512m",
            "-cp", pruebas + System.getProperty("path.separator") + rutas, "dev.jowy05.jscraft.bridge." + cual));
        orden.addAll(List.of(args));
        Process proceso = new ProcessBuilder(orden).directory(carpeta.toFile()).inheritIO().start();
        if (proceso.waitFor() != 0) throw new IllegalStateException("Hay pruebas que fallan. Lo que han dejado está en " + carpeta);
        vaciar(carpeta);
    }

    static void vaciar(Path carpeta) throws IOException {
        if (Files.exists(carpeta)) {
            try (Stream<Path> archivos = Files.walk(carpeta)) {
                for (Path archivo : archivos.sorted((a, b) -> b.compareTo(a)).toList()) Files.delete(archivo);
            }
        }
        Files.createDirectories(carpeta);
    }

    /** La de este archivo, se lance desde donde se lance. */
    static Path carpeta() {
        String fuente = System.getProperty("jdk.launcher.sourcefile");
        Path carpeta = fuente == null ? Path.of("native", "puente") : Path.of(fuente).toAbsolutePath().getParent();
        if (!Files.isDirectory(carpeta.resolve("src"))) throw new IllegalStateException("Lánzalo desde la raíz del proyecto");
        return carpeta.toAbsolutePath().normalize();
    }
}
