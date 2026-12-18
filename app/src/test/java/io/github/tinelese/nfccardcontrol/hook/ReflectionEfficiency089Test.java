package io.github.tinelese.nfccardcontrol.hook;

import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class ReflectionEfficiency089Test {
    public static class Target {
        private final String value;
        Target(String value) { this.value=value; }
        public String value() { return value; }
        public String value(int number) { return value+number; }
        public static String staticValue() { return "static"; }
        public void fail() throws IOException { throw new IOException("target error"); }
    }
    public static class Child extends Target {
        private final String second="second";
        Child() { super("base"); }
    }
    @Test public void cachedMemberUsesCurrentReceiverAndExactOverload() throws Exception {
        Target first=new Target("first"),second=new Target("second");
        assertEquals("first",Reflect.call(first,"value"));
        assertEquals("second",Reflect.call(second,"value"));
        assertEquals("second7",Reflect.call(second,"value",new Class<?>[]{int.class},7));
        assertEquals("first",Reflect.fieldByType(first,String.class.getName()));
        assertEquals("second",Reflect.fieldByType(second,String.class.getName()));
        assertEquals("static",Reflect.call(Target.class,"staticValue"));
        assertEquals("base",Reflect.call(new Child(),"value"));
    }
    @Test public void cacheCannotHideAmbiguousSubclassFieldOrInvocationFailure() throws Exception {
        Reflect.fieldByType(new Target("one"),String.class.getName());
        assertThrows(IllegalStateException.class,()->Reflect.fieldByType(new Child(),String.class.getName()));
        for(int i=0;i<2;i++) assertEquals("target error",
            assertThrows(IOException.class,()->Reflect.call(new Target("one"),"fail")).getMessage());
        assertThrows(NoSuchMethodException.class,()->Reflect.call(new Target("one"),"absent"));
    }
}
