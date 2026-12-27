import java.awt.image.BufferedImage;
import java.io.*;
import javax.imageio.ImageIO;

/** An image in memory: its pixels, and what is written of it and read back. */
public class Images {
    public static void main(String[] args) throws Exception {
        for (int type : new int[] {BufferedImage.TYPE_INT_RGB, BufferedImage.TYPE_3BYTE_BGR, BufferedImage.TYPE_BYTE_GRAY}) {
            BufferedImage image = new BufferedImage(5, 3, type);
            image.setRGB(1, 2, 0xff8040);
            for (String format : new String[] {"png", "gif", "bmp"}) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                boolean could = ImageIO.write(image, format, out);
                BufferedImage back = ImageIO.read(new ByteArrayInputStream(out.toByteArray()));
                System.out.printf("%s %s, %d bytes, %dx%d, %08x %08x%n", image.getType(), could ? format : "no " + format,
                        out.size(), back.getWidth(), back.getHeight(), back.getRGB(1, 2), back.getRGB(0, 0));
            }
        }
        System.exit(0);
    }
}
