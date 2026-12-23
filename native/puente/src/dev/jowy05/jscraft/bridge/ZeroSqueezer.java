package dev.jowy05.jscraft.bridge;

import java.util.Arrays;
import java.util.zip.Deflater;

/**
 * Un `Deflater` para lo que ya viene comprimido, como los archivos de región: guarda los datos tal cual y solo encoge
 * las rachas de ceros que rellenan los sectores, que son un tercio del mundo. Sale un 3 % más grande que comprimir de
 * verdad y gasta quince veces menos procesador. El resultado es deflate normal: lo abre cualquiera.
 */
final class ZeroSqueezer extends Deflater {
    /** Rachas más cortas no compensan: partir el bloque ya cuesta unos 20 bytes. */
    private static final int MIN_RUN = 48;
    private static final int MAX_RUN = 4096;
    private static final int MAX_STORED = 65535;
    private static final int STORED_HEADER = 5;
    private static final byte[] NOTHING = {};

    /** El bloque ya comprimido de cada racha, por su longitud. Se hacen según hacen falta. */
    private final byte[][] runs = new byte[MAX_RUN + 1][];
    private byte[] in = NOTHING;
    private int pos;
    private int end;
    private long read;
    private long written;
    private boolean finishing;
    private boolean finished;

    ZeroSqueezer() {
        super(NO_COMPRESSION, true);
        // De la clase madre solo interesa el tipo: se devuelve ya su memoria nativa.
        super.end();
    }

    @Override
    public void setInput(byte[] input, int off, int len) {
        in = input;
        pos = off;
        end = off + len;
    }

    @Override
    public boolean needsInput() {
        return pos >= end;
    }

    @Override
    public void finish() {
        finishing = true;
    }

    @Override
    public boolean finished() {
        return finished;
    }

    @Override
    public long getBytesRead() {
        return read;
    }

    @Override
    public long getBytesWritten() {
        return written;
    }

    @Override
    public void reset() {
        in = NOTHING;
        pos = 0;
        end = 0;
        read = 0;
        written = 0;
        finishing = false;
        finished = false;
    }

    @Override
    public void end() {
    }

    @Override
    public int deflate(byte[] out, int off, int len) {
        int o = off;
        int limit = off + len;
        while (pos < end) {
            int zeros = zerosFrom(pos, Math.min(end, pos + MAX_RUN));
            if (zeros >= MIN_RUN) {
                byte[] block = run(zeros);
                if (limit - o < block.length) break;
                System.arraycopy(block, 0, out, o, block.length);
                o += block.length;
                pos += zeros;
                read += zeros;
                continue;
            }
            int room = Math.min(limit - o - STORED_HEADER, MAX_STORED);
            if (room <= 0) break;
            int n = nextRun(pos, Math.min(end, pos + room)) - pos;
            o = storedHeader(out, o, n, false);
            System.arraycopy(in, pos, out, o, n);
            o += n;
            pos += n;
            read += n;
        }
        if (pos >= end && finishing && !finished && limit - o >= STORED_HEADER) {
            o = storedHeader(out, o, 0, true);
            finished = true;
        }
        written += o - off;
        return o - off;
    }

    private static int storedHeader(byte[] out, int o, int n, boolean last) {
        out[o] = (byte) (last ? 1 : 0);
        out[o + 1] = (byte) n;
        out[o + 2] = (byte) (n >> 8);
        out[o + 3] = (byte) ~n;
        out[o + 4] = (byte) (~n >> 8);
        return o + STORED_HEADER;
    }

    private int zerosFrom(int from, int to) {
        int i = from;
        while (i < to && in[i] == 0) i++;
        return i - from;
    }

    /** Dónde empieza la siguiente racha que merece la pena. Basta mirar uno de cada tantos bytes: en datos comprimidos casi no hay ceros. */
    private int nextRun(int from, int to) {
        int step = MIN_RUN / 2;
        for (int i = from + step; i < to; i += step) {
            if (in[i] != 0) continue;
            int start = i;
            while (start > from && in[start - 1] == 0) start--;
            if (start > from && zerosFrom(start, Math.min(end, start + MIN_RUN)) >= MIN_RUN) return start;
        }
        return to;
    }

    private byte[] run(int length) {
        byte[] block = runs[length];
        if (block == null) {
            Deflater deflater = new Deflater(BEST_COMPRESSION, true);
            byte[] buffer = new byte[256];
            deflater.setInput(new byte[length]);
            // SYNC_FLUSH deja el bloque cerrado y acabado en un byte entero: se puede pegar detrás de cualquier otro.
            block = Arrays.copyOf(buffer, deflater.deflate(buffer, 0, buffer.length, SYNC_FLUSH));
            deflater.end();
            runs[length] = block;
        }
        return block;
    }
}
