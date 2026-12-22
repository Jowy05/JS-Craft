package jsc.mgmt;
import java.lang.reflect.*; import java.util.*;
public class ManagementFactory {
  static final long T0=System.currentTimeMillis();
  @SuppressWarnings("unchecked") static <T> T px(Class<T> c){ return (T)Proxy.newProxyInstance(c.getClassLoader(),new Class<?>[]{c},(p,m,a)->{ String n=m.getName(); Class<?> r=m.getReturnType();
    if(n.equals("getUptime")) return System.currentTimeMillis()-T0; if(n.equals("getStartTime")) return T0; if(n.equals("getName")) return "0@android"; if(n.equals("getAvailableProcessors")) return Runtime.getRuntime().availableProcessors();
    if(r==long.class) return 0L; if(r==int.class) return 0; if(r==boolean.class) return false; if(r==double.class) return 0d; if(r==String.class) return ""; if(r==List.class) return List.of(); if(r==Map.class) return Map.of(); if(r.isArray()) return Array.newInstance(r.getComponentType(),0);
    if(r==MemoryUsage.class){ Runtime q=Runtime.getRuntime(); return new MemoryUsage(0,q.totalMemory()-q.freeMemory(),q.totalMemory(),q.maxMemory()); } if(n.equals("hashCode")) return 1; return null; }); }
  public static RuntimeMXBean getRuntimeMXBean(){ return px(RuntimeMXBean.class); }
  public static ThreadMXBean getThreadMXBean(){ return px(ThreadMXBean.class); }
  public static MemoryMXBean getMemoryMXBean(){ return px(MemoryMXBean.class); }
  public static OperatingSystemMXBean getOperatingSystemMXBean(){ return px(OperatingSystemMXBean.class); }
  public static List<GarbageCollectorMXBean> getGarbageCollectorMXBeans(){ return List.of(); }
  public static List<MemoryPoolMXBean> getMemoryPoolMXBeans(){ return List.of(); }
}
