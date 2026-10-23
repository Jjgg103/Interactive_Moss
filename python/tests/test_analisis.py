# Pruebas del análisis de espectros experimentales (analisis.py).
#
#   python -m pytest python/tests
#
# Las que simulan espectros con Nexus se saltan si Nexus no está instalado. Las de espectros
# reales solo se ejecutan si la variable MOSS_ESPECTROS apunta a la carpeta con
# Fe221205.txt (α-Fe por canal) y beta-hematina-acuoso-rt.txt.
import os
import sys

import numpy as np
import pytest

CARPETA = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
sys.path.insert(0, CARPETA)
import analisis as a  # noqa: E402

HUELLAS = [os.path.join(CARPETA, "HuellasMateriales.txt")]
N = 512


def guardar(ruta, *columnas):
    np.savetxt(ruta, np.column_stack(columnas), fmt="%.6f")
    return str(ruta)


def velocidad_transductor(vmax=6.0, no_lineal=0.12, pico=255.5):
    """Velocidad de cada canal de una onda triangular con una no linealidad (la velocidad se
    queda corta en el centro de cada rama), como la de un transductor real."""
    v, subida = a.velocidades_triangulo(N, vmax, pico)
    return v + no_lineal * ((v / vmax) ** 2 - 1), subida


def cuentas(v, componentes, total=2e6, semilla=0):
    """Espectro por canal con el modelo de absorbente delgado y ruido de Poisson."""
    rng = np.random.default_rng(semilla)
    absorcion = sum(a.absorcion(v, t, p) for t, p in componentes)
    return rng.poisson(total * (1 - absorcion)).astype(float)


ALFA_FE = ("sextete", {"is": 0.0, "qs": 0.0, "campo": 33.0, "anchura": 0.25, "profundidad": 0.08, "razon23": 2.0})
HEMATITA = ("sextete", {"is": 0.37, "qs": -0.20, "campo": 51.7, "anchura": 0.28, "profundidad": 0.05, "razon23": 2.0})


# ---------------------------------------------------------------- Calibración y plegado

def test_calibracion_alfa_fe_recupera_la_velocidad():
    v, _ = velocidad_transductor()
    calculada, info = a.calibrar_alfa_fe(cuentas(v, [ALFA_FE]))
    # Lejos de los extremos de cada rama (donde la onda da la vuelta) la velocidad debe coincidir
    lejos = np.abs(v) < 5.5
    assert np.max(np.abs(calculada - v)[lejos]) < 0.01
    assert all(info["cuadratica"])


def test_muestra_calibrada_con_alfa_fe(tmp_path):
    v, _ = velocidad_transductor(vmax=10.0)
    ref = guardar(tmp_path / "alfa.txt", cuentas(v, [ALFA_FE], semilla=1))
    muestra = guardar(tmp_path / "muestra.txt", cuentas(v, [HEMATITA], semilla=2))
    vel, y, s, info = a.preparar(muestra, ("alfa_fe", ref))
    mejor, _ = a.descomponer(vel, y, s)
    _, comps = a.desempaquetar(mejor.x, mejor.tipos)
    assert mejor.tipos == ["sextete"]
    assert comps[0]["is"] == pytest.approx(0.37, abs=0.01)
    assert comps[0]["campo"] == pytest.approx(51.7, abs=0.15)


def test_plegado_por_simetria_encuentra_el_pico():
    v, _ = a.velocidades_triangulo(N, 10.0, 257.3)
    _, _, pico, diferencia = a.plegar_por_simetria(cuentas(v, [HEMATITA]), 10.0)
    assert pico == pytest.approx(257.3, abs=0.2)
    assert diferencia < 1.5


# ---------------------------------------------------------------- Ajuste e incertidumbres

def test_incertidumbre_cubre_el_valor_real(tmp_path):
    doblete = ("doblete", {"is": 1.05, "qs": 2.6, "anchura": 0.3, "profundidad": 0.04, "razon": 1.0})
    v = np.linspace(-4, 4, N)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "d.txt", v, cuentas(v, [doblete], total=1e6)))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    _, comps = a.desempaquetar(mejor.x, mejor.tipos)
    _, sig = a.desempaquetar(mejor.sigma, mejor.tipos)
    assert mejor.tipos == ["doblete"]
    for nombre, real in (("is", 1.05), ("qs", 2.6)):
        assert 0 < sig[0][nombre] < 0.05
        assert abs(comps[0][nombre] - real) < 3 * sig[0][nombre]


def test_referencia_libre_recupera_el_desplazamiento(tmp_path):
    # Fuente de Co en Rh: el espectro sale desplazado −0.114 mm/s respecto al α-Fe
    desplazada = ("sextete", dict(HEMATITA[1], **{"is": 0.37 - 0.114}))
    v = np.linspace(-10, 10, N)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "h.txt", v, cuentas(v, [desplazada])))
    opc = a.Opciones(referencia_is=None)
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    a.verificar(mejor, a.leer_huellas(HUELLAS), opc)
    assert mejor.veredicto == "si"
    assert mejor.referencia == pytest.approx(0.114, abs=0.03)


def test_pendiente_fija(tmp_path):
    v = np.linspace(-10, 10, N)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "h.txt", v, cuentas(v, [HEMATITA])))
    mejor, _ = a.descomponer(vel, y, s, a.Opciones(pendiente=0.0))
    assert mejor.x[1] == 0.0


# ---------------------------------------------------------------- Espectros simulados con Nexus

def espectro_nexus(capas, vmax):
    nx = pytest.importorskip("nexus")
    v = np.linspace(-vmax, vmax, N)
    muestra = []
    for material, sitios, espesor in capas:
        m = nx.Material.Template(getattr(nx.lib.material, material))
        m.hyperfine_sites = [nx.Hyperfine(magnetic_field=b, isotropic=True, isomer=is_, quadrupole=q, weight=w)
                             for is_, b, q, w in sitios]
        muestra.append(nx.Layer(material=m, thickness=espesor))
    exp = nx.Experiment(beam=nx.Beam(polarization=0), objects=[nx.Sample(layers=muestra)],
                        isotope=nx.lib.moessbauer.Fe57)
    t = np.real(np.array(nx.MoessbauerSpectrum(experiment=exp, velocity=v, id="s").Calculate())).flatten()
    return v, np.random.default_rng(1).poisson(1e6 * t / t.max()).astype(float)


FE = ("Fe", [(0.0, 33.0, 0, 1)], 1500)
HEMATITA_NX = ("Fe2O3", [(0.37, 51.7, -0.20, 1)], 3000)
DESCONOCIDO = ("Fe2O3", [(1.05, 0, 2.6, 1)], 2000)


@pytest.mark.parametrize("capas, vmax, veredicto, materiales", [
    ([HEMATITA_NX], 10, "si", {"hematita"}),
    ([("Fe3O4", [(0.27, 49.0, 0.0, 1), (0.67, 46.0, 0.0, 2)], 3000)], 10, "si", {"magnetita"}),
    ([FE, HEMATITA_NX], 10, "si", {"alfa-Fe", "hematita"}),
    ([("SS_enriched", [(-0.09, 0, 0, 1)], 50)], 4, "si", {"acero inoxidable"}),
    ([DESCONOCIDO], 4, "no", set()),
    ([FE, DESCONOCIDO], 8, "parcial", {"alfa-Fe"}),
], ids=["hematita", "magnetita", "alfaFe+hematita", "acero", "desconocido", "alfaFe+desconocido"])
def test_identifica_materiales_simulados_con_nexus(tmp_path, capas, vmax, veredicto, materiales):
    v, y = espectro_nexus(capas, vmax)
    vel, y, s, _ = a.preparar(guardar(tmp_path / "e.txt", v, y))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    a.verificar(mejor, a.leer_huellas(HUELLAS), opc)
    assert mejor.veredicto == veredicto
    assert {asig[0] for asig in mejor.asignacion.values()} == materiales


# ---------------------------------------------------------------- Espectros reales (opcional)

ESPECTROS = os.environ.get("MOSS_ESPECTROS")
reales = pytest.mark.skipif(not ESPECTROS, reason="MOSS_ESPECTROS no está definida")


@reales
def test_real_alfa_fe_calibrado_consigo_mismo():
    ref = os.path.join(ESPECTROS, "Fe221205.txt")
    vel, y, s, _ = a.preparar(ref, ("alfa_fe", ref))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    a.verificar(mejor, a.leer_huellas(HUELLAS), opc)
    assert mejor.veredicto == "si"
    assert {asig[0] for asig in mejor.asignacion.values()} == {"alfa-Fe"}


@reales
def test_real_beta_hematina_no_esta_en_la_biblioteca():
    vel, y, s, _ = a.preparar(os.path.join(ESPECTROS, "beta-hematina-acuoso-rt.txt"),
                              ("alfa_fe", os.path.join(ESPECTROS, "Fe221205.txt")))
    opc = a.Opciones()
    mejor, _ = a.descomponer(vel, y, s, opc)
    a.incertidumbres(vel, y, s, mejor, opc)
    a.verificar(mejor, a.leer_huellas(HUELLAS), opc)
    _, comps = a.desempaquetar(mejor.x, mejor.tipos)
    assert mejor.veredicto == "no"
    # El doblete estrecho de la β-hematina
    assert any(t == "doblete" and abs(c["is"] - 0.25) < 0.05 and abs(abs(c["qs"]) - 0.74) < 0.05
               for t, c in zip(mejor.tipos, comps))
