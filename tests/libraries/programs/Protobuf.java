import com.google.protobuf.*;
import com.google.protobuf.DescriptorProtos.*;
import java.util.*;

public class Protobuf {
    public static void main(String[] a) throws Exception {
        var file = FileDescriptorProto.newBuilder().setName("t.proto").addMessageType(DescriptorProto.newBuilder().setName("T")
                .addField(FieldDescriptorProto.newBuilder().setName("n").setNumber(1).setType(FieldDescriptorProto.Type.TYPE_INT32))
                .addField(FieldDescriptorProto.newBuilder().setName("s").setNumber(2).setType(FieldDescriptorProto.Type.TYPE_STRING).setLabel(FieldDescriptorProto.Label.LABEL_REPEATED))).build();
        var type = Descriptors.FileDescriptor.buildFrom(file, new Descriptors.FileDescriptor[0]).findMessageTypeByName("T");
        var m = DynamicMessage.newBuilder(type).setField(type.findFieldByName("n"), 300).addRepeatedField(type.findFieldByName("s"), "é").addRepeatedField(type.findFieldByName("s"), "b").build();
        byte[] b = m.toByteArray();
        System.out.println(HexFormat.of().formatHex(b));
        System.out.println(DynamicMessage.parseFrom(type, b).equals(m));
        System.out.print(TextFormat.printer().printToString(m));
        try { DynamicMessage.parseFrom(type, Arrays.copyOf(b, 3 + 1)); } catch (InvalidProtocolBufferException e) { System.out.println(e.getMessage()); }
        System.out.println(Struct.newBuilder().putFields("k", Value.newBuilder().setNumberValue(1.5).build()).build().getFieldsMap().keySet() + " " + Timestamp.newBuilder().setSeconds(5).build().getSeconds());
    }
}
