from django.core.exceptions import RequestDataTooBig
from django.core.files.uploadhandler import FileUploadHandler


class BoundedUploadHandler(FileUploadHandler):
    """Stop oversized uploads while reading, before forms create any records."""

    def __init__(self, request=None):
        super().__init__(request)
        self.received = 0
        staff = bool(getattr(getattr(request, 'user', None), 'is_staff', False))
        self.limit = (105 if staff else 5) * 1024 * 1024

    def receive_data_chunk(self, raw_data, start):
        self.received += len(raw_data)
        if self.received > self.limit:
            raise RequestDataTooBig('Upload size limit exceeded')
        return raw_data

    def file_complete(self, file_size):
        return None
