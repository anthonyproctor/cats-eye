# Cats Eye home hub for a NAS or home server. Standard library only, so the image is just Python.
# Use host networking so mDNS discovery works and devices see the real LAN address:
#   docker build -t catseye-hub hub/
#   docker run -d --name catseye-hub --network host --restart unless-stopped \
#     -v catseye-data:/var/lib/catseye-hub -v catseye-key:/etc/catseye-hub catseye-hub
#   docker exec catseye-hub python3 /opt/catseye-hub/catseye_hub.py code
FROM python:3.11-slim
RUN useradd --system --home /var/lib/catseye-hub catseye \
 && mkdir -p /opt/catseye-hub /var/lib/catseye-hub /etc/catseye-hub \
 && chown catseye /var/lib/catseye-hub /etc/catseye-hub
COPY catseye_hub.py /opt/catseye-hub/
USER catseye
EXPOSE 8765
VOLUME ["/var/lib/catseye-hub", "/etc/catseye-hub"]
CMD ["python3", "/opt/catseye-hub/catseye_hub.py", "serve", "--port", "8765", "--mdns", \
     "--db", "/var/lib/catseye-hub/hub.db", "--key-file", "/etc/catseye-hub/hub.key"]
