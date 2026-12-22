package jsc;
import java.io.ByteArrayOutputStream;
public interface HKDFParameterSpec extends java.security.spec.AlgorithmParameterSpec {
  static Builder ofExtract(){ return new Builder(); }
  final class Builder { final ByteArrayOutputStream ikm=new ByteArrayOutputStream(), salt=new ByteArrayOutputStream(); Builder(){}
    public Builder addIKM(byte[] b){ ikm.write(b,0,b.length); return this; } public Builder addSalt(byte[] b){ salt.write(b,0,b.length); return this; }
    public ExtractThenExpand thenExpand(byte[] info,int len){ return new ExtractThenExpand(this,info,len); } }
  final class ExtractThenExpand implements HKDFParameterSpec { final Builder b; final byte[] info; final int len; ExtractThenExpand(Builder b,byte[] i,int l){ this.b=b; info=i==null?new byte[0]:i; len=l; } }
}
