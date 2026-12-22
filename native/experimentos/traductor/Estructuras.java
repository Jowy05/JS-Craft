import java.io.*; import java.util.*; import java.util.concurrent.*; import java.util.concurrent.atomic.*; import java.util.zip.*;
import net.minecraft.SharedConstants; import net.minecraft.nbt.*; import net.minecraft.util.datafix.*;
/** Estructuras <salida> <jars...|@lista> : pasa a la version actual los edificios (data/x/structure/*.nbt) guardados con versiones viejas de Minecraft.
 *  Si no, el servidor los convierte al aparecer cada uno: en un movil son decenas de segundos parado y mas de 100 MB. Usa el conversor del propio juego. */
public class Estructuras {
  public static void main(String[] a) throws Exception {
    if(a[1].startsWith("@")){ var l=new ArrayList<String>(List.of(a[0])); l.addAll(java.nio.file.Files.readAllLines(java.nio.file.Path.of(a[1].substring(1)))); a=l.toArray(new String[0]); }
    SharedConstants.tryDetectVersion(); int hoy=SharedConstants.getCurrentVersion().dataVersion().version(); var fixer=DataFixers.getDataFixer(); new File(a[0]).mkdirs();
    AtomicInteger viejas=new AtomicInteger(),mal=new AtomicInteger(); int jars=0; ExecutorService ex=Executors.newFixedThreadPool(Math.max(2,Runtime.getRuntime().availableProcessors()/2)); long t=System.currentTimeMillis();
    for(int i=1;i<a.length;i++){ File f=new File(a[i]); if(!f.getName().endsWith(".jar")) continue; Map<String,Future<byte[]>> m=new LinkedHashMap<>(); boolean hay=false;
      try(ZipFile z=new ZipFile(f)){
        for(ZipEntry e:Collections.list(z.entries())){ if(e.isDirectory()||m.containsKey(e.getName())) continue; byte[] b=z.getInputStream(e).readAllBytes(); String n=e.getName();
          if(!n.matches("data/[^/]+/structure/.*\\.nbt")){ m.put(n,CompletableFuture.completedFuture(b)); continue; } hay=true;
          m.put(n,ex.submit(()->{ try { CompoundTag c=NbtIo.readCompressed(new ByteArrayInputStream(b),NbtAccounter.unlimitedHeap()); int v=NbtUtils.getDataVersion(c,500); if(v>=hoy) return b;
            CompoundTag r=NbtUtils.addCurrentDataVersion(DataFixTypes.STRUCTURE.updateToCurrentVersion(fixer,c,v)); ByteArrayOutputStream o=new ByteArrayOutputStream(); NbtIo.writeCompressed(r,o); viejas.incrementAndGet(); return o.toByteArray(); } catch(Throwable x){ mal.incrementAndGet(); return b; } })); }
        if(!hay) continue; jars++;
        try(ZipOutputStream o=new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(new File(a[0],f.getName()))))){ o.setLevel(3); for(var e:m.entrySet()){ ZipEntry q=new ZipEntry(e.getKey()); q.setTime(315532800000L); o.putNextEntry(q); o.write(e.getValue().get()); } } } }
    ex.shutdown(); System.out.println(viejas+" edificios pasados a la version "+hoy+" en "+jars+" mods, "+mal+" sin poder, "+(System.currentTimeMillis()-t)/1000+" s"); System.exit(0);
  }
}
