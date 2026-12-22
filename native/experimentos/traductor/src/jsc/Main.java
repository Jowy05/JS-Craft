package jsc;
import java.util.*;
public class Main {
  static final java.io.PrintStream O=System.out;
  static void vuelca(){ for(var e:Thread.getAllStackTraces().entrySet()){ Thread t=e.getKey(); if(e.getValue().length==0) continue; O.println("HILO "+t.getName()+" "+t.getState()); int n=0; for(var s:e.getValue()){ if(n++>28) break; O.println("    "+s); } } O.flush(); }
  static String mem(){ Runtime r=Runtime.getRuntime(); String p=""; try(var b=new java.io.BufferedReader(new java.io.FileReader("/proc/self/smaps_rollup"))){ for(String l;(l=b.readLine())!=null;) if(l.startsWith("Rss")||l.startsWith("Pss:")||l.startsWith("Pss_Anon")||l.startsWith("Private_Dirty")||l.startsWith("Pss_File")) p+=l.replaceAll("\\s+"," ").replace(" kB","")+" "; }catch(Exception e){} return "heap usado "+((r.totalMemory()-r.freeMemory())>>20)+" total "+(r.totalMemory()>>20)+" max "+(r.maxMemory()>>20)+" MB | kB "+p; }
  static void perfil(int desde,int seg){ Thread t=new Thread(()->{ try{ Thread.sleep(desde*1000L); Thread sv=null; for(Thread x:Thread.getAllStackTraces().keySet()) if(x.getName().equals("Server thread")) sv=x; Map<String,Integer> cima=new HashMap<>(),inc=new HashMap<>(); int n=0; long fin=System.currentTimeMillis()+seg*1000L;
      while(System.currentTimeMillis()<fin){ var st=sv.getStackTrace(); if(st.length>0){ n++; Set<String> v=new HashSet<>(); cima.merge(st[0].getClassName()+"."+st[0].getMethodName(),1,Integer::sum); for(var e:st){ String k=e.getClassName()+"."+e.getMethodName(); if(v.add(k)) inc.merge(k,1,Integer::sum); } } Thread.sleep(7); }
      StringBuilder b=new StringBuilder("PERFIL muestras "+n+"\n CIMA\n"); final int m=n; cima.entrySet().stream().sorted((p,q)->q.getValue()-p.getValue()).limit(28).forEach(e->b.append("  "+100*e.getValue()/m+"% "+e.getKey()+"\n")); b.append(" INCLUSIVO\n"); inc.entrySet().stream().sorted((p,q)->q.getValue()-p.getValue()).limit(75).forEach(e->b.append("  "+100*e.getValue()/m+"% "+e.getKey()+"\n")); O.print(b); O.flush(); }catch(Throwable e){ e.printStackTrace(O); } },"perfil"); t.setDaemon(true); t.start(); }
  /** -Djsc.vigila=true : con el servidor en marcha, crear el archivo "perfil" (dentro, los segundos) o "pilas" en su carpeta y el resultado sale en el registro */
  static void vigila(){ Thread t=new Thread(()->{ try{ for(;;){ Thread.sleep(1000); java.io.File p=new java.io.File("perfil"),q=new java.io.File("pilas"); if(p.exists()){ int n=20; try(var r=new java.io.BufferedReader(new java.io.FileReader(p))){ n=Integer.parseInt(r.readLine().trim()); } catch(Exception e){} p.delete(); perfil(0,n); } if(q.exists()){ q.delete(); vuelca(); } } }catch(Exception e){} },"vigila"); t.setDaemon(true); t.start(); }
  public static void main(String[] a) throws Throwable {
    if(Boolean.getBoolean("jsc.vigila")) vigila();
    Thread.setDefaultUncaughtExceptionHandler((t,e)->{ O.println("MUERE "+t); e.printStackTrace(O); });
    String pf=System.getProperty("jsc.props"); if(pf!=null) try(var r=new java.io.FileReader(pf)){ Properties q=new Properties(); q.load(r); for(String k:q.stringPropertyNames()) System.setProperty(k,q.getProperty(k)); }
    if(!Boolean.getBoolean("jsc.limite")) try { Class<?> v=Class.forName("dalvik.system.VMRuntime"); Object r=v.getMethod("getRuntime").invoke(null); v.getMethod("clearGrowthLimit").invoke(r); } catch(Throwable t){ O.println("sin clearGrowthLimit "+t); }
    int d=Integer.getInteger("jsc.dump",0), m=Integer.getInteger("jsc.mem",0);
    if(Integer.getInteger("jsc.perfil",0)>0) perfil(Integer.getInteger("jsc.perfil"),20);
    if(d>0){ Thread t=new Thread(()->{ try{ Thread.sleep(d*1000L); }catch(Exception e){} vuelca(); },"volcador"); t.setDaemon(true); t.start(); }
    if(m>0){ Thread t=new Thread(()->{ try{ for(;;){ Thread.sleep(m*1000L); O.println("MEM "+mem()); O.flush(); } }catch(Exception e){} },"medidor"); t.setDaemon(true); t.start(); }
    if(Boolean.getBoolean("jsc.gc")){ Thread t=new Thread(()->{ try{ for(;;){ Thread.sleep(20000); System.gc(); Thread.sleep(1500); O.println("TRAS GC "+mem()); O.flush(); } }catch(Exception e){} },"gc"); t.setDaemon(true); t.start(); }
    try { Class.forName("jsc.Fab").getMethod("prepara").invoke(null); } catch(ClassNotFoundException e){}
    try { Class.forName(System.getProperty("jsc.main","net.minecraft.server.Main")).getMethod("main",String[].class).invoke(null,(Object)a); } catch(Throwable t){ O.println("MAIN"); t.printStackTrace(O); }
    O.println("main ha vuelto"); O.flush();
    while(true){ boolean v=false; for(Thread t:Thread.getAllStackTraces().keySet()) if(t.getName().equals("Server thread")&&t.isAlive()) v=true; if(!v) break; Thread.sleep(500); }
    O.println("fin"); O.flush(); System.exit(0); }
}
