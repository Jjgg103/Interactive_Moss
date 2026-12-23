# Avisos de terceros

Interactive_Moss se distribuye bajo la GNU General Public License v3.0 (`LICENSE`) porque su motor
de cálculo usa Nexus, que tiene esa licencia, y los instaladores lo incluyen.

| Componente | Uso | Licencia |
|---|---|---|
| [Nexus](https://gitlab.desy.de/fs-mcp/nuclear-nexus), Lars Bocklage (DESY) | simulación y ajuste | GPL-3.0 |
| NumPy, SciPy, pybaselines | cálculo | BSD-3-Clause |
| Matplotlib | gráficas | licencia de Matplotlib (tipo PSF) |
| Python | intérprete, en los instaladores | PSF-2.0 |
| PyInstaller | empaquetado | GPL-2.0 o posterior, con excepción para los programas empaquetados |
| OpenJDK | Java, en los instaladores | GPL-2.0 con excepción de Classpath |

Las listas de materiales e isótopos de `python/` se generan a partir de la biblioteca de Nexus.

Nada de lo anterior está en este repositorio, salvo esas listas. Los instaladores sí incluyen los
componentes y también las bibliotecas nativas de Nexus (Ceres, glog, NLopt, pagmo, TBB, etc.). Quien
distribuya un instalador debe conservar sus avisos y ofrecer el código fuente correspondiente, como
pide la GPL.
