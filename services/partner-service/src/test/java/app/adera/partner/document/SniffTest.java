package app.adera.partner.document;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Files are recognised by their first bytes, never by the name or the type the browser claims. */
class SniffTest {

	@Test
	void pdfPngJpegOnly() {
		assertThat(DocumentService.sniff("%PDF-1.7 ...".getBytes())).containsExactly("application/pdf", "pdf");
		assertThat(DocumentService.sniff(new byte[] { (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0 })).containsExactly("image/png", "png");
		assertThat(DocumentService.sniff(new byte[] { (byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0 })).containsExactly("image/jpeg", "jpg");
		assertThat(DocumentService.sniff("MZ\u0090\u0000".getBytes())).isNull();
		assertThat(DocumentService.sniff("<svg/>".getBytes())).isNull();
		assertThat(DocumentService.sniff(new byte[0])).isNull();
	}

}
