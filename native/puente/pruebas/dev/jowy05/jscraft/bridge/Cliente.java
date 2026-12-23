package dev.jowy05.jscraft.bridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/** Lo que haría la app: manda líneas y lee líneas. */
final class Cliente {
    private final SocketChannel canal;
    private final BufferedReader entrada;

    Cliente(Path socket) {
        try {
            canal = SocketChannel.open(StandardProtocolFamily.UNIX);
            canal.connect(UnixDomainSocketAddress.of(socket));
            entrada = new BufferedReader(new InputStreamReader(Channels.newInputStream(canal), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void manda(String texto) {
        try {
            ByteBuffer datos = ByteBuffer.wrap(texto.getBytes(StandardCharsets.UTF_8));
            while (datos.hasRemaining()) canal.write(datos);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** La siguiente línea, o `null` si se ha cerrado. */
    JsonObject lee() {
        try {
            String linea = entrada.readLine();
            return linea == null ? null : JsonParser.parseString(linea).getAsJsonObject();
        } catch (IOException e) {
            return null;
        }
    }

    void finDeEscritura() {
        try {
            canal.shutdownOutput();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void cierra() {
        try {
            canal.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
