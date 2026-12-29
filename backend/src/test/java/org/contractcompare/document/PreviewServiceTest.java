package org.contractcompare.document;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.contractcompare.common.AppException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PreviewServiceTest {
    @Test
    void returnsPdfAndRemovesTemporaryInput() throws Exception {
        var files = mock(FilesService.class);
        var office = mock(OfficeClient.class);
        when(files.info("owner", "file"))
                .thenReturn(new FilesService.FileInfo("file", "a.doc", "doc", 8, "hash"));
        when(files.content("owner", "file")).thenReturn(new byte[] {1, 2, 3});
        when(files.get("owner", "file")).thenReturn(Map.of());
        byte[] pdf;
        try (var document = new PDDocument();
                var out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.save(out);
            pdf = out.toByteArray();
        }
        when(office.preview(any(), eq("doc"))).thenReturn(pdf);
        assertThat(new PreviewService(files, office).pdf("owner", "file")).isEqualTo(pdf);
        var input = ArgumentCaptor.forClass(Path.class);
        verify(office).preview(input.capture(), eq("doc"));
        assertThat(Files.exists(input.getValue())).isFalse();
        verify(files).get("owner", "file");
    }

    @Test
    void rejectsUnauthorizedOrUnscannedFilesBeforeConversion() {
        var files = mock(FilesService.class);
        var office = mock(OfficeClient.class);
        when(files.info("other", "file")).thenThrow(AppException.notFound());
        assertThatThrownBy(() -> new PreviewService(files, office).pdf("other", "file"))
                .isInstanceOf(AppException.class);
        when(files.info("owner", "file"))
                .thenReturn(new FilesService.FileInfo("file", "a.docx", "docx", 8, "hash"));
        when(files.content("owner", "file"))
                .thenThrow(new AppException(409, "FILE_NOT_READY", "未扫描"));
        assertThatThrownBy(() -> new PreviewService(files, office).pdf("owner", "file"))
                .hasMessageContaining("未扫描");
        verifyNoInteractions(office);
    }

    @Test
    void deletionDuringConversionCannotReturnPreview() throws Exception {
        var files = mock(FilesService.class);
        var office = mock(OfficeClient.class);
        when(files.info("owner", "file"))
                .thenReturn(new FilesService.FileInfo("file", "a.doc", "doc", 8, "hash"));
        when(files.content("owner", "file")).thenReturn(new byte[] {1});
        try (var document = new PDDocument();
                var out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.save(out);
            when(office.preview(any(), eq("doc"))).thenReturn(out.toByteArray());
        }
        when(files.get("owner", "file")).thenThrow(AppException.notFound());
        assertThatThrownBy(() -> new PreviewService(files, office).pdf("owner", "file"))
                .isInstanceOf(AppException.class);
        var input = ArgumentCaptor.forClass(Path.class);
        verify(office).preview(input.capture(), eq("doc"));
        assertThat(Files.exists(input.getValue())).isFalse();
    }

    @Test
    void reusesCachedPreviewAndEvictsWhenDeleted() throws Exception {
        var files = mock(FilesService.class);
        var office = mock(OfficeClient.class);
        when(files.info("owner", "file"))
                .thenReturn(new FilesService.FileInfo("file", "a.doc", "doc", 8, "hash"));
        when(files.content("owner", "file")).thenReturn(new byte[] {1, 2, 3});
        when(files.get("owner", "file")).thenReturn(Map.of());
        byte[] pdf;
        try (var document = new PDDocument();
                var out = new ByteArrayOutputStream()) {
            document.addPage(new PDPage());
            document.save(out);
            pdf = out.toByteArray();
        }
        when(office.preview(any(), eq("doc"))).thenReturn(pdf);
        var service = new PreviewService(files, office);
        assertThat(service.pdf("owner", "file")).isEqualTo(pdf);
        assertThat(service.pdf("owner", "file")).isEqualTo(pdf);
        verify(office, times(1)).preview(any(), eq("doc"));
        when(files.get("owner", "file")).thenThrow(AppException.notFound());
        assertThatThrownBy(() -> service.pdf("owner", "file")).isInstanceOf(AppException.class);
    }
}
