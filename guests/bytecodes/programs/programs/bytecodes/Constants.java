package programs.bytecodes;

/**
 * What ldc, ldc_w and ldc2_w load (JVMS 6.5, 5.1): an int, a float, a long, a double, a String, a class. A method
 * handle, a method type and a constant made at first use (CONSTANT_Dynamic) are in the assembled programs, as javac
 * makes none of them from plain Java; aconst_null and the short forms for small numbers are here too.
 */
public final class Constants {
    static class Thing {}
    interface Kind {}

    static Object id(Object o) { return o; }

    public static String numbersFromThePool() {
        int i = 123456789;
        float f = 3.4028235e38f;
        long l = 1234567890123456789L;
        double d = 2.718281828459045;
        return i + "," + f + "," + l + "," + d;
    }

    public static String texts() {
        String empty = "", plain = "plain", odd = "tab\there \"quoted\" \\ \u00e9\u4e2d\ud83d\ude00 end", nul = "a\u0000b";
        return empty + "|" + plain + "|" + odd + "|" + nul;
    }

    public static String oneTextIsOneObject() {
        // JVMS 5.1: a String constant is the same object wherever it is loaded.
        Object a = "same", b = Other.same(), c = id("sa" + "me");
        return (a == b) + "," + (a == c) + "," + (a == "other");
    }

    static class Other {
        static Object same() { return "same"; }
    }

    public static String classes() {
        Class<?> thing = Thing.class, kind = Kind.class, self = Constants.class, object = Object.class;
        return (thing == Thing.class) + "," + (thing == kind) + "," + (self == Constants.class) + "," + (object == Object.class) + "," + (thing == new Thing().getClass());
    }

    public static String classesOfArraysAndSmallKinds() {
        Class<?> ints = int[].class, things = Thing[].class, grid = int[][].class, small = int.class, nothing = void.class;
        return (ints == new int[0].getClass()) + "," + (things == new Thing[0].getClass()) + "," + (grid == ints) + "," + (small == Integer.TYPE) + "," + (nothing == Void.TYPE)
                + "," + (small == ints);
    }

    public static String namesOfClasses() {
        return Thing.class.getName() + "," + int[].class.getName() + "," + Thing[][].class.getName() + "," + int.class.getName() + "," + Kind.class.isInterface();
    }

    public static String nullIsAConstant() {
        Object none = null;
        Thing thing = null;
        int[] array = null;
        return none + "," + (thing == none) + "," + (array == null);
    }

    public static String moreThan255Constants() {
        // The pool's first 255 places are taken by the numbers; the text after them needs ldc_w.
        float sum = 0;
        sum += 1001f; sum += 1002f; sum += 1003f; sum += 1004f; sum += 1005f; sum += 1006f; sum += 1007f; sum += 1008f; sum += 1009f; sum += 1010f;
        sum += 1011f; sum += 1012f; sum += 1013f; sum += 1014f; sum += 1015f; sum += 1016f; sum += 1017f; sum += 1018f; sum += 1019f; sum += 1020f;
        sum += 1021f; sum += 1022f; sum += 1023f; sum += 1024f; sum += 1025f; sum += 1026f; sum += 1027f; sum += 1028f; sum += 1029f; sum += 1030f;
        sum += 1031f; sum += 1032f; sum += 1033f; sum += 1034f; sum += 1035f; sum += 1036f; sum += 1037f; sum += 1038f; sum += 1039f; sum += 1040f;
        sum += 1041f; sum += 1042f; sum += 1043f; sum += 1044f; sum += 1045f; sum += 1046f; sum += 1047f; sum += 1048f; sum += 1049f; sum += 1050f;
        sum += 1051f; sum += 1052f; sum += 1053f; sum += 1054f; sum += 1055f; sum += 1056f; sum += 1057f; sum += 1058f; sum += 1059f; sum += 1060f;
        sum += 1061f; sum += 1062f; sum += 1063f; sum += 1064f; sum += 1065f; sum += 1066f; sum += 1067f; sum += 1068f; sum += 1069f; sum += 1070f;
        sum += 1071f; sum += 1072f; sum += 1073f; sum += 1074f; sum += 1075f; sum += 1076f; sum += 1077f; sum += 1078f; sum += 1079f; sum += 1080f;
        sum += 1081f; sum += 1082f; sum += 1083f; sum += 1084f; sum += 1085f; sum += 1086f; sum += 1087f; sum += 1088f; sum += 1089f; sum += 1090f;
        sum += 1091f; sum += 1092f; sum += 1093f; sum += 1094f; sum += 1095f; sum += 1096f; sum += 1097f; sum += 1098f; sum += 1099f; sum += 1100f;
        sum += 1101f; sum += 1102f; sum += 1103f; sum += 1104f; sum += 1105f; sum += 1106f; sum += 1107f; sum += 1108f; sum += 1109f; sum += 1110f;
        sum += 1111f; sum += 1112f; sum += 1113f; sum += 1114f; sum += 1115f; sum += 1116f; sum += 1117f; sum += 1118f; sum += 1119f; sum += 1120f;
        sum += 1121f; sum += 1122f; sum += 1123f; sum += 1124f; sum += 1125f; sum += 1126f; sum += 1127f; sum += 1128f; sum += 1129f; sum += 1130f;
        sum += 1131f; sum += 1132f; sum += 1133f; sum += 1134f; sum += 1135f; sum += 1136f; sum += 1137f; sum += 1138f; sum += 1139f; sum += 1140f;
        sum += 1141f; sum += 1142f; sum += 1143f; sum += 1144f; sum += 1145f; sum += 1146f; sum += 1147f; sum += 1148f; sum += 1149f; sum += 1150f;
        sum += 1151f; sum += 1152f; sum += 1153f; sum += 1154f; sum += 1155f; sum += 1156f; sum += 1157f; sum += 1158f; sum += 1159f; sum += 1160f;
        sum += 1161f; sum += 1162f; sum += 1163f; sum += 1164f; sum += 1165f; sum += 1166f; sum += 1167f; sum += 1168f; sum += 1169f; sum += 1170f;
        sum += 1171f; sum += 1172f; sum += 1173f; sum += 1174f; sum += 1175f; sum += 1176f; sum += 1177f; sum += 1178f; sum += 1179f; sum += 1180f;
        sum += 1181f; sum += 1182f; sum += 1183f; sum += 1184f; sum += 1185f; sum += 1186f; sum += 1187f; sum += 1188f; sum += 1189f; sum += 1190f;
        sum += 1191f; sum += 1192f; sum += 1193f; sum += 1194f; sum += 1195f; sum += 1196f; sum += 1197f; sum += 1198f; sum += 1199f; sum += 1200f;
        sum += 1201f; sum += 1202f; sum += 1203f; sum += 1204f; sum += 1205f; sum += 1206f; sum += 1207f; sum += 1208f; sum += 1209f; sum += 1210f;
        sum += 1211f; sum += 1212f; sum += 1213f; sum += 1214f; sum += 1215f; sum += 1216f; sum += 1217f; sum += 1218f; sum += 1219f; sum += 1220f;
        sum += 1221f; sum += 1222f; sum += 1223f; sum += 1224f; sum += 1225f; sum += 1226f; sum += 1227f; sum += 1228f; sum += 1229f; sum += 1230f;
        sum += 1231f; sum += 1232f; sum += 1233f; sum += 1234f; sum += 1235f; sum += 1236f; sum += 1237f; sum += 1238f; sum += 1239f; sum += 1240f;
        sum += 1241f; sum += 1242f; sum += 1243f; sum += 1244f; sum += 1245f; sum += 1246f; sum += 1247f; sum += 1248f; sum += 1249f; sum += 1250f;
        sum += 1251f; sum += 1252f; sum += 1253f; sum += 1254f; sum += 1255f; sum += 1256f; sum += 1257f; sum += 1258f; sum += 1259f; sum += 1260f;
        String late = "a text that is loaded with ldc_w";
        int alsoLate = 987654321;
        return (int) sum + "," + late + "," + alsoLate + "," + Thing.class.isInterface();
    }

    private Constants() {}
}
