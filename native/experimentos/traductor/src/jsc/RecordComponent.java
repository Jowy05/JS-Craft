package jsc;
import java.lang.annotation.Annotation; import java.lang.reflect.*;
/** Sustituto de java.lang.reflect.RecordComponent para Android 10. Lo crea J10.getRecordComponents. */
public final class RecordComponent implements AnnotatedElement {
  private final Class<?> duenyo; private final String nombre,desc;
  RecordComponent(Class<?> d,String n,String t){ duenyo=d; nombre=n; desc=t; }
  public String getName(){ return nombre; }
  public Class<?> getDeclaringRecord(){ return duenyo; }
  public Class<?> getType(){
    switch(desc.charAt(0)){ case 'I': return int.class; case 'Z': return boolean.class; case 'J': return long.class; case 'F': return float.class; case 'D': return double.class; case 'B': return byte.class; case 'S': return short.class; case 'C': return char.class; }
    try { return Class.forName((desc.charAt(0)=='L'?desc.substring(1,desc.length()-1):desc).replace('/','.'),false,duenyo.getClassLoader()); } catch(ClassNotFoundException e){ throw new NoClassDefFoundError(desc); }
  }
  public Method getAccessor(){ try { return duenyo.getDeclaredMethod(nombre); } catch(NoSuchMethodException e){ return null; } }
  public Type getGenericType(){ Method m=getAccessor(); return m==null?getType():m.getGenericReturnType(); }
  public String getGenericSignature(){ return null; }
  public <T extends Annotation> T getAnnotation(Class<T> a){ Method m=getAccessor(); return m==null?null:m.getAnnotation(a); }
  public Annotation[] getAnnotations(){ return getDeclaredAnnotations(); }
  public Annotation[] getDeclaredAnnotations(){ Method m=getAccessor(); return m==null?new Annotation[0]:m.getDeclaredAnnotations(); }
  public String toString(){ return getType().getTypeName()+" "+nombre; }
}
