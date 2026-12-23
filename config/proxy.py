import ipaddress


class LocalProxyMiddleware:
    """Nginx overwrites X-Real-IP; Gunicorn is reachable only on loopback."""
    def __init__(self, get_response):
        self.get_response = get_response

    def __call__(self, request):
        if request.META.get("REMOTE_ADDR") in ("127.0.0.1", "::1"):
            try:
                address = str(ipaddress.ip_address(request.META.get("HTTP_X_REAL_IP", "")))
            except ValueError:
                pass
            else:
                request.META["REMOTE_ADDR"] = address
        return self.get_response(request)
