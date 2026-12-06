# k.LAB Python client

Use Python to connect to k.LAB services, submit observations, monitor their jobs and
inspect a digital twin or its scientific results. The SDK includes synchronous and
native asyncio clients. A k.LAB deployment supplies the worldview, models, computation
and access rights.

For a first notebook, the handbook walks through downloading the example and its
data, installing JupyterLab, and running the cells on Windows, macOS or Linux.
[Run the handbook notebook](https://integratedmodelling.github.io/klab-handbook/notebooks/index.html)

To install the latest integrated client in a Python 3.11+ virtual environment,
install Git and run the following command.

```sh
python -m pip install --upgrade "klab-python-client @ git+https://github.com/integratedmodelling/klab-services.git@develop#subdirectory=python-client"
```

If you already have this repository checked out, install that checkout and run
the offline example from the repository root.

```sh
python -m pip install ./python-client
python python-client/examples/offline_scientific_read.py
```

The second command round-trips a scientific snapshot in a fresh process, including
an exact integer, a decimal, zero and a missing value. It runs without a server.

| What you want to do | Where to start |
|---|---|
| Connect an application, observe, recover a job or release a scope | [Application guide](docs/applications.md) |
| Choose a service or API, inspect a graph, read data or subscribe to events | [API and monitoring guide](docs/api.md) |
| Decide whether Python can replace a Java workflow | [Java parity and staged completion plan](docs/java-parity.md) |
| Reproduce the integration or assess its test coverage | [Branch audit and verification](docs/integration.md) |

This is a development SDK for applications with an explicit service configuration.
Core workflows passed Python, loopback HTTP and simulator tests. A Java serializer
round trip checked the observation request against distribution `202612051034`. The
[Java/Python comparison](docs/stage-one.md) and [scientific data checks](docs/stage-two.md)
record authenticated runs, including the normal distribution and geospatial component
that preserve elevation values, units and missing cells in standalone GeoTIFFs.
