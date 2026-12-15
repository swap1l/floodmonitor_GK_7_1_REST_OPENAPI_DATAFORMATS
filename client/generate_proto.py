from pathlib import Path
import sys
import grpc_tools
from grpc_tools import protoc

CLIENT_DIR = Path(__file__).resolve().parent
PROTO_DIR = CLIENT_DIR.parent / "src" / "main" / "proto"
WELL_KNOWN_DIR = Path(grpc_tools.__file__).resolve().parent / "_proto"
PROTO_FILE = PROTO_DIR / "flood_monitor.proto"

exit_code = protoc.main([
    "grpc_tools.protoc",
    f"-I{PROTO_DIR}",
    f"-I{WELL_KNOWN_DIR}",
    f"--python_out={CLIENT_DIR}",
    f"--grpc_python_out={CLIENT_DIR}",
    str(PROTO_FILE),
])
sys.exit(exit_code)
