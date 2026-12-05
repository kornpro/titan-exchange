package dev.starterkit.sample.upload;

import java.io.IOException;
import javax.imageio.IIOException;

import dev.starterkit.core.api.ApiResponse;
import dev.starterkit.core.api.BusinessException;
import dev.starterkit.core.api.ErrorCode;
import dev.starterkit.core.util.ImageUtils;
import dev.starterkit.sample.upload.LocalUploadStore.SavedUpload;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/uploads")
public class UploadController {
    private static final int THUMBNAIL_EDGE = 512;
    private static final long MAX_IMAGE_PIXELS = 12_000_000;

    private final LocalUploadStore store;

    public UploadController(LocalUploadStore store) {
        this.store = store;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<SavedUpload<Void>> upload(@RequestPart("file") MultipartFile file) throws IOException {
        requireContent(file);
        return ApiResponse.ok(store.store(output -> {
            try (var input = file.getInputStream()) {
                input.transferTo(output);
            }
            return null;
        }));
    }

    @PostMapping(path = "/thumbnail", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<SavedUpload<ImageUtils.Dimensions>> thumbnail(@RequestPart("file") MultipartFile file)
            throws IOException {
        requireContent(file);
        try {
            return ApiResponse.ok(store.store(output -> {
                try (var input = file.getInputStream()) {
                    return ImageUtils.writePngThumbnail(input, output, THUMBNAIL_EDGE, MAX_IMAGE_PIXELS);
                }
            }));
        } catch (ImageUtils.UnsupportedImageException exception) {
            throw new BusinessException(ErrorCode.UNSUPPORTED_MEDIA_TYPE);
        } catch (ImageUtils.ImageTooLargeException exception) {
            throw new BusinessException(ErrorCode.PAYLOAD_TOO_LARGE);
        } catch (IIOException exception) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }

    private static void requireContent(MultipartFile file) {
        if (file.isEmpty()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST);
        }
    }
}
