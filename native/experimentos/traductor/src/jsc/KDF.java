package jsc;
import javax.crypto.*; import javax.crypto.spec.SecretKeySpec; import java.io.*;
/** HKDF (RFC 5869) para Android, que no trae javax.crypto.KDF. */
public final class KDF {
  final String mac; KDF(String m){ mac=m; }
  public static KDF getInstance(String a){ return new KDF("Hmac"+a.replace("HKDF-","").replace("-","")); }
  public byte[] deriveData(java.security.spec.AlgorithmParameterSpec p){ try { HKDFParameterSpec.ExtractThenExpand s=(HKDFParameterSpec.ExtractThenExpand)p; Mac m=Mac.getInstance(mac); byte[] salt=s.b.salt.size()==0?new byte[m.getMacLength()]:s.b.salt.toByteArray();
    m.init(new SecretKeySpec(salt,mac)); byte[] prk=m.doFinal(s.b.ikm.toByteArray()); m.init(new SecretKeySpec(prk,mac)); ByteArrayOutputStream o=new ByteArrayOutputStream(); byte[] t={}; for(int i=1;o.size()<s.len;i++){ m.update(t); m.update(s.info); m.update((byte)i); t=m.doFinal(); o.write(t,0,t.length); }
    return java.util.Arrays.copyOf(o.toByteArray(),s.len); } catch(java.security.GeneralSecurityException e){ throw new RuntimeException(e); } }
  public SecretKey deriveKey(String alg,java.security.spec.AlgorithmParameterSpec p){ return new SecretKeySpec(deriveData(p),alg); }
}
