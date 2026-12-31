import java.nio.file.*;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.store.*;

/** An index on the disk: written, committed, opened again, searched. */
public class Lucene {
    public static void main(String[] a) throws Exception {
        java.util.logging.LogManager.getLogManager().reset();
        Path p = Files.createTempDirectory("lucene");
        try (Directory d = FSDirectory.open(p); IndexWriter w = new IndexWriter(d, new IndexWriterConfig(new StandardAnalyzer()))) {
            String[] texts = {"the quick brown fox", "a lazy dog", "the fox and the dog", "nothing here"};
            for (int i = 0; i < texts.length; i++) {
                Document x = new Document();
                x.add(new TextField("t", texts[i], Field.Store.YES));
                x.add(new StringField("id", "" + i, Field.Store.YES));
                w.addDocument(x);
            }
            w.commit();
            w.deleteDocuments(new Term("id", "3"));
            w.updateDocument(new Term("id", "1"), new Document());
        }
        try (Directory d = FSDirectory.open(p); DirectoryReader r = DirectoryReader.open(d)) {
            IndexSearcher s = new IndexSearcher(r);
            System.out.println(r.numDocs() + " " + r.numDeletedDocs());
            for (String t : new String[] {"fox", "dog", "nothing"}) {
                StringBuilder b = new StringBuilder(t);
                for (ScoreDoc h : s.search(new TermQuery(new Term("t", t)), 10).scoreDocs) b.append(' ').append(s.storedFields().document(h.doc).get("id"));
                System.out.println(b);
            }
            System.out.println(d.getClass().getSimpleName());
        }
    }
}
