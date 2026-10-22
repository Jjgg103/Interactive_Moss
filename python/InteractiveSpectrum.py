import os
os.environ['LC_ALL'] = 'C'
os.environ['LC_NUMERIC'] = 'C'
os.environ['LANG'] = 'C'

import locale
locale.setlocale(locale.LC_ALL, 'C')

# Ventana interactiva: sliders que recalculan el espectro al moverlos, efectos experimentales
# simulados y ajuste con Nexus. moss_engine la abre con iniciar(args) y los parámetros del
# último espectro generado en la ventana Java, en uno de sus dos modos de controles:
# - "nexus":  los parámetros de Nexus en bruto (campo, ángulos, Lamb-Mössbauer, Isotropic).
# - "fisico": temperatura, campo externo, cristal y áreas de los picos, con los mismos
#             modelos que FisicaMossbauer.java (Debye, Brillouin, razones A2/A3 y A+/A-).
import math
import threading
from fractions import Fraction
import tkinter as tk
from tkinter import filedialog, messagebox
import numpy as np
import matplotlib.pyplot as plt
from matplotlib.backends.backend_tkagg import FigureCanvasTkAgg
from scipy.integrate import quad
import nexus as nx

# ----------------------------------------------------------------------
# Redirección de salida a archivo de log
# ----------------------------------------------------------------------
# Se escribe en el directorio de trabajo (carpeta del usuario fijada por Java):
# junto al script no se puede escribir cuando la aplicación está instalada
_log_file = open("interactivo.log", "w", buffering=1, encoding="utf-8")

def log(*args, **kwargs):
    print(*args, **kwargs)
    print(*args, file=_log_file, **kwargs)

# ----------------------------------------------------------------------
# Constantes
# ----------------------------------------------------------------------
SEED = 42
NUM_CANALES = 512
_drift_freq = 1.0 / NUM_CANALES

haz = nx.Beam(polarization=0)

# Los fija iniciar() con lo que llega de Java
material_base = None
isotope_obj   = None
velocidades   = None

# ----------------------------------------------------------------------
# Modelos de los controles físicos (mismas fórmulas que FisicaMossbauer.java)
# ----------------------------------------------------------------------
C = 299792458.0            # m/s
K_B_EV = 8.617333262e-5    # eV/K
K_B_J = 1.380649e-23       # J/K
U_EV = 931.49410242e6      # energía en reposo de 1 u (eV)
U_KG = 1.66053906660e-27   # kg
TEMPERATURA_REFERENCIA = 300.0
SPINS = ["0", "1/2", "1", "3/2", "2", "5/2", "3", "7/2"]
ORDENES = ["Ferro/ferri", "Antiferro"]

def _integral_debye(n, limite):
    # ∫₀^limite xⁿ/(eˣ-1) dx. Por encima de x = 60 el integrando es despreciable
    integrando = lambda x: x**n / np.expm1(x) if x > 0 else (1.0 if n == 1 else 0.0)
    return quad(integrando, 0.0, min(limite, 60.0))[0]

def lamb_moessbauer(temperatura, debye, energia_ev, masa_u):
    # f = exp(-(6 E_R / k θ) [1/4 + (T/θ)² ∫₀^{θ/T} x/(eˣ-1) dx]),  E_R = E² / 2Mc²
    recoil = energia_ev**2 / (2.0 * masa_u * U_EV)
    r = temperatura / debye
    termino = 0.25 + (r * r * _integral_debye(1, 1.0 / r) if r > 0 else 0.0)
    return math.exp(-6.0 * recoil / (K_B_EV * debye) * termino)

def doppler_segundo_orden(temperatura, debye, masa_u):
    # δ = -(9 k θ / 16 M c) [1 + 8 (T/θ)⁴ ∫₀^{θ/T} x³/(eˣ-1) dx]  (mm/s)
    r = temperatura / debye
    termino = 1.0 + (8.0 * r**4 * _integral_debye(3, 1.0 / r) if r > 0 else 0.0)
    return -9.0 * K_B_J * debye / (16.0 * masa_u * U_KG * C) * termino * 1000.0

def _coth(x):
    # Para x pequeño, coth(x) ≈ 1/x + x/3 evita la cancelación numérica
    return 1 / x + x / 3 if abs(x) < 1e-6 else 1 / math.tanh(x)

def _brillouin(s, x):
    c1 = (2 * s + 1) / (2 * s)
    c2 = 1 / (2 * s)
    return c1 * _coth(c1 * x) - c2 * _coth(c2 * x)

def imanacion_reducida(temperatura, temperatura_orden, spin):
    # M(T)/M(0) en campo medio: solución de m = B_S(3S/(S+1) · Tc/T · m), por bisección
    if spin <= 0 or temperatura >= temperatura_orden:
        return 0.0
    if temperatura <= 0:
        return 1.0
    a = 3.0 * spin / (spin + 1.0) * temperatura_orden / temperatura
    bajo, alto = 1e-12, 1.0
    for _ in range(100):
        m = 0.5 * (bajo + alto)
        if _brillouin(spin, a * m) > m:
            bajo = m
        else:
            alto = m
    return 0.5 * (bajo + alto)

def razon_sextete(theta):
    # A2/A3 con el campo a θ grados del haz: 4 sin²θ / (1 + cos²θ)
    c2 = math.cos(math.radians(theta))**2
    return 4.0 * (1.0 - c2) / (1.0 + c2)

def angulo_sextete(razon):
    # Ángulo (0 a 90°) que da la razón A2/A3: cos²θ = (4 - x) / (4 + x)
    x = min(4.0, max(0.0, razon))
    return math.degrees(math.acos(math.sqrt((4.0 - x) / (4.0 + x))))

def angulo_doblete(razon):
    # Ángulo β del gradiente con el haz que da A+/A-: cos²β = (5r - 3) / (3 (1 + r))
    r = min(3.0, max(0.6, razon))
    c2 = (5.0 * r - 3.0) / (3.0 * (1.0 + r))
    return math.degrees(math.acos(math.sqrt(min(1.0, max(0.0, c2)))))

def estado_fisico(c):
    """Traduce los controles físicos (dict c) a lo que necesita Nexus, como ControlesFisicos.java."""
    interno = c["campo_saturacion"] * imanacion_reducida(c["temperatura"], c["temperatura_orden"], c["spin"])
    externo = c["campo_externo"]
    # Ferro: el hiperfino es antiparalelo a la imanación; antiferro: spin-flop, en cuadratura
    if interno == 0:
        efectivo = externo
    elif c["antiferro"]:
        efectivo = math.hypot(interno, externo)
    else:
        efectivo = abs(interno - externo)
    # El campo externo orienta la muestra (salvo en un antiferromagnético con orden)
    orientado = externo > 0 and not (c["antiferro"] and interno > 0)
    isotropico = c["polvo"] and not orientado
    if orientado:
        theta = c["angulo_campo"]
    elif isotropico:
        theta = 0.0
    else:
        theta = angulo_sextete(c["razon_sextete"]) + c["angulo_muestra"]
    beta = 0.0 if isotropico else angulo_doblete(c["razon_doblete"]) + c["angulo_muestra"]

    f = lamb_moessbauer(c["temperatura"], c["debye"], isotope_obj.energy, isotope_obj.mass)
    sod = (doppler_segundo_orden(c["temperatura"], c["debye"], isotope_obj.mass)
           - doppler_segundo_orden(TEMPERATURA_REFERENCIA, c["debye"], isotope_obj.mass))
    return {"campo_interno": interno, "campo_efectivo": efectivo, "orientado": orientado,
            "isotropico": isotropico, "theta": theta, "beta": beta, "f": f, "sod": sod}

def transicion_dipolar():
    # true si la transición es 1/2 -> 3/2 (como ⁵⁷Fe) o si Nexus no da los spins
    spins = (getattr(isotope_obj, "spin_ground", None), getattr(isotope_obj, "spin_excited", None))
    return None in spins or spins == (0.5, 1.5)

# ----------------------------------------------------------------------
# Cálculo del espectro
# ----------------------------------------------------------------------
# params lleva los valores que recibe Nexus (en modo físico ya traducidos) y los efectos experimentales
def crear_sitio(params, quadrupole, peso):
    return nx.Hyperfine(
        isomer=params["isomer_shift"],
        magnetic_field=params["magnetic_field"],
        magnetic_theta=params["magnetic_theta"],
        magnetic_phi=params["magnetic_phi"],
        quadrupole=quadrupole,
        quadrupole_alpha=params["quadrupole_alpha"],
        quadrupole_beta=params["quadrupole_beta"],
        quadrupole_gamma=params["quadrupole_gamma"],
        quadrupole_asymmetry=params["quadrupole_asymmetry"],
        isotropic=params["isotropic"],
        broadening=params["broadening"],
        weight=peso,
    )

def crear_experimento(params, sitios):
    # Material fresco a partir del de biblioteca; capa -> muestra -> experimento
    material = nx.Material.Template(material_base)
    material.hyperfine_sites = sitios
    material.lamb_moessbauer = params["lamb_moessbauer"]
    capa    = nx.Layer(material=material, thickness=params["espesor"])
    muestra = nx.Sample(layers=[capa])
    return nx.Experiment(beam=haz, objects=[muestra], isotope=isotope_obj)

def calcular_espectro(params):
    # 1. Sitios hiperfinos (distribución gaussiana de QS)
    num_sitios = 5
    qs_central = params["quadrupole"]
    sigma_qs   = params["qs_sigma"]

    if sigma_qs < 0.001:
        sitios = [crear_sitio(params, qs_central, 1.0)]
    else:
        qs_vals = np.linspace(qs_central - 2*sigma_qs, qs_central + 2*sigma_qs, num_sitios)
        pesos = np.exp(-0.5 * ((qs_vals - qs_central) / sigma_qs)**2)
        pesos = pesos / np.sum(pesos)
        sitios = [crear_sitio(params, qs_val, peso) for qs_val, peso in zip(qs_vals, pesos)]

    # 2. Espectro ideal
    exp = crear_experimento(params, sitios)
    espectro = nx.MoessbauerSpectrum(experiment=exp, velocity=velocidades, id="Interactive")

    intensidad_ideal = np.real(np.array(espectro.Calculate())).flatten()
    log(f"QS central={qs_central:.3f} sigma={sigma_qs:.3f} | I min={intensidad_ideal.min():.4f} max={intensidad_ideal.max():.4f}")

    # 3. No linealidad Doppler
    coeff  = params["nonlinear_coeff"]
    v_dist = velocidades + coeff * velocidades**3
    I_dist = np.interp(v_dist, velocidades, intensidad_ideal)

    # 4. Artefactos experimentales (semilla fija)
    np.random.seed(SEED)
    canal_eff  = 1.0 + params["canal_sigma"] * np.random.randn(NUM_CANALES)
    drift_fact = 1.0 + params["drift_amplitud"] * np.sin(2*np.pi*_drift_freq*np.arange(NUM_CANALES))

    # 5. Efecto geométrico
    factor_geo = 1.0 - params["geometric_smearing"] * (v_dist**2)

    # 6. Cuentas y ruido
    N0 = params["source_counts"]
    B  = params["background"]
    expected = (N0 * I_dist) * factor_geo * canal_eff * drift_fact + B
    conteos  = np.random.poisson(expected)
    transmision = conteos / (N0 + B)
    transmision += np.random.normal(0, params["inst_noise"], size=len(velocidades))

    return v_dist, transmision

def _formatear(v):
    return str(int(v)) if v == int(v) else str(v)

# ----------------------------------------------------------------------
# Ventana
# ----------------------------------------------------------------------
def iniciar(args):
    """Abre la ventana con los argumentos de "moss_engine interactivo" y espera a que se cierre."""
    global material_base, isotope_obj, velocidades
    fisico = args.modo == "fisico"
    material_name, isotope_name = args.material, args.isotopo
    # Intervalo de velocidades elegido en la ventana principal; el eje X queda fijo en él
    vel_min, vel_max = args.velocidad_min, args.velocidad_max
    log(f"Argumentos -> material: {material_name} | isotopo: {isotope_name} | velocidad: {vel_min} a {vel_max} mm/s | modo: {args.modo}")

    material_base = getattr(nx.lib.material, material_name)
    isotope_obj   = getattr(nx.lib.moessbauer, isotope_name)
    velocidades   = np.linspace(vel_min, vel_max, NUM_CANALES)
    log(f"Material base: {material_base}")
    log(f"Isótopo base: {isotope_obj}")

    # Datos y ajuste mostrados; "pendiente" agrupa en un solo cálculo varios cambios seguidos
    estado = {"velocidad": None, "intensidad": None, "ajuste": None, "pendiente": False,
              "info": "", "orientado": False, "polvo": args.polvo}

    ventana = tk.Tk()
    # 1100x850 o menos si la pantalla es pequeña (se reservan ~80 px para la barra de tareas y el título)
    ancho = min(1100, ventana.winfo_screenwidth())
    alto = min(850, ventana.winfo_screenheight() - 80)
    ventana.geometry(f"{ancho}x{alto}+{(ventana.winfo_screenwidth() - ancho) // 2}+0")
    modo_texto = "controles físicos" if fisico else "controles de Nexus"
    ventana.title(f"Espectro Mössbauer – {material_name} / {isotope_name} ({modo_texto})")

    fig, ax = plt.subplots(figsize=(6, 4), layout="constrained")
    ax.set_xlabel("Velocidad (mm/s)")
    ax.set_ylabel("Transmisión Relativa")
    ax.grid(alpha=0.5)
    ax.set_title(f"{material_name} – {isotope_name}")
    # Con el límite fijado, autoscale_view() solo reajusta el eje Y
    ax.set_xlim(vel_min, vel_max)

    linea,     = ax.plot([], [], marker='.', color='black', linestyle='None',
                         markersize=3, label="Datos")
    linea_fit, = ax.plot([], [], color='red', linewidth=1.5, label="Ajuste")
    ax.legend()

    # El panel se empaqueta antes que el gráfico: si falta espacio, encoge el gráfico y no los controles
    panel = tk.Frame(ventana)
    panel.pack(side=tk.BOTTOM, fill=tk.X, padx=10, pady=5)

    canvas = FigureCanvasTkAgg(fig, master=ventana)
    canvas.get_tk_widget().pack(side=tk.TOP, fill=tk.BOTH, expand=True)

    # Tres columnas (hiperfinos y muestra, controles del modo, efectos experimentales)
    # y debajo una barra con los botones y los valores calculados
    col_hf   = tk.LabelFrame(panel, text="Hiperfinos y muestra", padx=4, pady=0)
    col_modo = tk.LabelFrame(panel, text="Muestra y entorno" if fisico else "Campo, orientación y Lamb-Mössbauer",
                             padx=4, pady=0)
    col_exp  = tk.LabelFrame(panel, text="Efectos experimentales", padx=4, pady=0)
    for i, col in enumerate((col_hf, col_modo, col_exp)):
        col.grid(row=0, column=i, sticky="nsew", padx=3)
        col.columnconfigure(1, weight=1)
        panel.columnconfigure(i, weight=1)
    barra = tk.Frame(panel)
    barra.grid(row=1, column=0, columnspan=3, sticky="ew", pady=(4, 0))

    def programar(*_):
        # Se recalcula una sola vez aunque cambien varios controles a la vez (sincronización)
        if not estado["pendiente"]:
            estado["pendiente"] = True
            ventana.after_idle(actualizar_espectro)

    def agregar_slider(marco, fila, texto, variable, desde, hasta, res=0.01, comando=programar):
        tk.Label(marco, text=texto).grid(row=fila, column=0, sticky="w", padx=5, pady=0)
        # width=10 (grosor de la barra) y pady=0 para que el panel quepa en pantallas de 768 px
        s = tk.Scale(marco, variable=variable, from_=desde, to=hasta,
                     resolution=res, orient=tk.HORIZONTAL, length=160, width=10,
                     command=comando)
        s.grid(row=fila, column=1, sticky="we", padx=5, pady=0)
        return s

    # Comunes a los dos modos (Nexus espera todos los ángulos en grados). El isomer shift
    # es el de 300 K: en modo físico se le suma el desplazamiento Doppler de segundo orden.
    var_isomer   = tk.DoubleVar(value=args.isomer_shift)
    var_QS       = tk.DoubleVar(value=args.cuadrupolo)
    var_qs_sigma = tk.DoubleVar(value=args.qs_sigma)
    var_asym     = tk.DoubleVar(value=args.cuadrupolo_asimetria)
    var_broad    = tk.DoubleVar(value=args.ensanchamiento)   # Nexus exige >= 1
    var_espesor  = tk.DoubleVar(value=args.espesor / 1000.0)   # µm
    var_ang_mues = tk.DoubleVar(value=args.angulo_muestra)
    agregar_slider(col_hf, 0, "Isomer shift (mm/s)", var_isomer, -1.0, 2.0)
    agregar_slider(col_hf, 1, "Quadrupole (mm/s)",   var_QS,     0.0, 4.0)
    agregar_slider(col_hf, 2, "QS Sigma",            var_qs_sigma, 0.0, 0.5)
    agregar_slider(col_hf, 3, "Asymmetry (η)",       var_asym,   0.0, 1.0)
    agregar_slider(col_hf, 4, "Broadening (mm/s)",   var_broad,  1.0, 5.0)
    agregar_slider(col_hf, 5, "Espesor (µm)",        var_espesor, 0.1, 100.0, 0.1)
    agregar_slider(col_hf, 6, "Ángulo muestra (°)",  var_ang_mues, 0.0, 80.0, 0.1)

    if fisico:
        var_T        = tk.DoubleVar(value=args.temperatura)
        var_Bext     = tk.DoubleVar(value=args.campo_externo)
        var_ang_campo = tk.DoubleVar(value=args.angulo_campo)
        var_sextete  = tk.DoubleVar(value=args.razon_sextete)
        var_doblete  = tk.DoubleVar(value=args.razon_doblete)
        var_polvo    = tk.BooleanVar(value=args.polvo)   # lo que se ve; lo elegido va en estado["polvo"]

        def al_mover_sextete(*_):
            # Con la muestra orientada, A2/A3 y el ángulo del campo externo son lo mismo
            # (en el mismo lado de 90° en que estaba el campo)
            r = var_sextete.get()
            if estado["orientado"] and abs(razon_sextete(var_ang_campo.get()) - r) > 0.005:
                angulo = angulo_sextete(r)
                if var_ang_campo.get() > 90:
                    angulo = 180 - angulo
                var_ang_campo.set(round(angulo, 1))
            programar()

        def al_marcar_polvo():
            estado["polvo"] = var_polvo.get()
            programar()

        agregar_slider(col_modo, 0, "Temperatura (K)",     var_T,     1, 1500, 1)
        agregar_slider(col_modo, 1, "Campo externo (T)",   var_Bext,  0.0, 15.0, 0.1)
        agregar_slider(col_modo, 2, "Ángulo del campo (°)", var_ang_campo, 0.0, 180.0, 0.1)
        s_sextete = agregar_slider(col_modo, 3, "A2/A3 (sextete)", var_sextete, 0.0, 4.0,
                                   comando=al_mover_sextete)
        s_doblete = agregar_slider(col_modo, 4, "A+/A− (doblete)", var_doblete, 0.6, 3.0)
        cb_polvo = tk.Checkbutton(col_modo, text="Polvo (orientaciones al azar: 3:2:1)",
                                  variable=var_polvo, command=al_marcar_polvo)
        cb_polvo.grid(row=5, column=0, columnspan=2, sticky="w", padx=5, pady=0)

        # Propiedades del cristal: se recalcula al pulsar Intro o al salir del campo
        cristal = tk.Frame(col_modo)
        cristal.grid(row=6, column=0, columnspan=2, sticky="w", padx=5)

        def campo_numerico(fila, col, texto, valor, positivo):
            tk.Label(cristal, text=texto).grid(row=fila, column=col, sticky="w", padx=(0, 3))
            var = tk.StringVar(value=_formatear(valor))
            entrada = tk.Entry(cristal, textvariable=var, width=7)
            entrada.grid(row=fila, column=col + 1, sticky="w", padx=(0, 10))
            fondo = entrada.cget("bg")
            ultimo = {"valor": valor}

            def leer(*_):
                # Si no es válido se marca en rojo y se sigue usando el último valor válido
                try:
                    v = float(var.get().strip().replace(",", "."))
                    valido = math.isfinite(v) and (v > 0 if positivo else v >= 0)
                except ValueError:
                    valido = False
                entrada.config(bg=fondo if valido else "#ffc8c8")
                if valido and v != ultimo["valor"]:
                    ultimo["valor"] = v
                    programar()

            entrada.bind("<Return>", leer)
            entrada.bind("<FocusOut>", leer)
            return lambda: ultimo["valor"]

        def menu(fila, col, texto, opciones, valor):
            tk.Label(cristal, text=texto).grid(row=fila, column=col, sticky="w", padx=(0, 3))
            var = tk.StringVar(value=valor)
            m = tk.OptionMenu(cristal, var, *opciones, command=programar)
            m.config(pady=0)
            m.grid(row=fila, column=col + 1, sticky="w", padx=(0, 10))
            return var

        leer_debye  = campo_numerico(0, 0, "θ Debye (K):", args.debye, True)
        var_spin    = menu(0, 2, "Spin S:", SPINS, args.spin)
        leer_t_orden = campo_numerico(1, 0, "T orden (K):", args.temperatura_orden, False)
        leer_b0     = campo_numerico(1, 2, "B hf 0 K (T):", args.campo_saturacion, False)
        var_orden   = menu(2, 0, "Orden:", ORDENES, ORDENES[1] if args.antiferro else ORDENES[0])
    else:
        var_Bhf   = tk.DoubleVar(value=args.campo_magnetico)
        var_theta = tk.DoubleVar(value=args.campo_theta)
        var_phi   = tk.DoubleVar(value=0.0)
        var_lamb  = tk.DoubleVar(value=args.lamb_moessbauer)
        var_alpha = tk.DoubleVar(value=args.cuadrupolo_alpha)
        var_beta  = tk.DoubleVar(value=args.cuadrupolo_beta)
        var_gamma = tk.DoubleVar(value=args.cuadrupolo_gamma)
        var_iso   = tk.BooleanVar(value=args.isotropico)
        agregar_slider(col_modo, 0, "Magnetic field (T)", var_Bhf,   0.0, 55.0)
        agregar_slider(col_modo, 1, "Magnetic θ (°)",     var_theta, 0.0, 180.0, 0.1)
        agregar_slider(col_modo, 2, "Magnetic φ (°)",     var_phi,   0.0, 360.0, 0.1)
        agregar_slider(col_modo, 3, "Lamb-Mössbauer",     var_lamb,  0.0, 1.0)
        agregar_slider(col_modo, 4, "Quadrupole α (°)",   var_alpha, 0.0, 360.0, 0.1)
        agregar_slider(col_modo, 5, "Quadrupole β (°)",   var_beta,  0.0, 180.0, 0.1)
        agregar_slider(col_modo, 6, "Quadrupole γ (°)",   var_gamma, 0.0, 360.0, 0.1)
        tk.Checkbutton(col_modo, text="Isotropic", variable=var_iso, command=programar).grid(
            row=7, column=0, columnspan=2, sticky="w", padx=5, pady=0)

    var_counts = tk.DoubleVar(value=100000)
    var_bg     = tk.DoubleVar(value=2000)
    var_inst   = tk.DoubleVar(value=0.0)
    var_canal  = tk.DoubleVar(value=0.01)
    var_drift  = tk.DoubleVar(value=0.01)
    var_nonlin = tk.DoubleVar(value=0.0002)
    var_geo    = tk.DoubleVar(value=0.0005)
    agregar_slider(col_exp, 0, "Source counts",     var_counts, 1000, 1000000, 1000)
    agregar_slider(col_exp, 1, "Background",        var_bg,     0, 20000, 100)
    agregar_slider(col_exp, 2, "Inst. noise",       var_inst,   0.0, 0.05, 0.001)
    agregar_slider(col_exp, 3, "Canal σ",           var_canal,  0.0, 0.05, 0.001)
    agregar_slider(col_exp, 4, "Drift amplitud",    var_drift,  0.0, 0.05, 0.001)
    agregar_slider(col_exp, 5, "No linealidad",     var_nonlin, 0.0, 0.002, 0.0001)
    agregar_slider(col_exp, 6, "Efecto Geométrico", var_geo,    0.0, 0.005, 0.0001)

    # ------------------------------------------------------------------
    # Lectura de controles y refresco
    # ------------------------------------------------------------------
    def leer_parametros():
        # Devuelve los parámetros de Nexus y, en modo físico, el estado calculado (None en el otro)
        angulo_muestra = var_ang_mues.get()
        p = {
            "isomer_shift":         var_isomer.get(),
            "quadrupole":           var_QS.get(),
            "qs_sigma":             var_qs_sigma.get(),
            "quadrupole_asymmetry": var_asym.get(),
            "broadening":           var_broad.get(),
            # El haz atraviesa espesor / cos ψ (nm)
            "espesor":              var_espesor.get() * 1000.0 / math.cos(math.radians(angulo_muestra)),
            "source_counts":        var_counts.get(),
            "background":           var_bg.get(),
            "inst_noise":           var_inst.get(),
            "canal_sigma":          var_canal.get(),
            "drift_amplitud":       var_drift.get(),
            "nonlinear_coeff":      var_nonlin.get(),
            "geometric_smearing":   var_geo.get(),
        }
        if not fisico:
            p.update({
                "magnetic_field":   var_Bhf.get(),
                "magnetic_theta":   var_theta.get(),
                "magnetic_phi":     var_phi.get(),
                "quadrupole_alpha": var_alpha.get(),
                "quadrupole_beta":  var_beta.get(),
                "quadrupole_gamma": var_gamma.get(),
                "lamb_moessbauer":  var_lamb.get(),
                "isotropic":        var_iso.get(),
            })
            return p, None

        ef = estado_fisico({
            "temperatura":       var_T.get(),
            "campo_externo":     var_Bext.get(),
            "angulo_campo":      var_ang_campo.get(),
            "debye":             leer_debye(),
            "spin":              float(Fraction(var_spin.get())),
            "temperatura_orden": leer_t_orden(),
            "campo_saturacion":  leer_b0(),
            "antiferro":         var_orden.get() == ORDENES[1],
            "polvo":             estado["polvo"],
            "razon_sextete":     var_sextete.get(),
            "razon_doblete":     var_doblete.get(),
            "angulo_muestra":    angulo_muestra,
        })
        # Solo el ángulo β del gradiente (α = γ = 0), como en la ventana Java
        p.update({
            "isomer_shift":     p["isomer_shift"] + ef["sod"],
            "magnetic_field":   ef["campo_efectivo"],
            "magnetic_theta":   ef["theta"],
            "magnetic_phi":     0.0,
            "quadrupole_alpha": 0.0,
            "quadrupole_beta":  ef["beta"],
            "quadrupole_gamma": 0.0,
            "lamb_moessbauer":  ef["f"],
            "isotropic":        ef["isotropico"],
        })
        return p, ef

    def sincronizar_fisicos(ef):
        # Si el campo externo orienta la muestra deja de ser un polvo (sin perder lo que eligió
        # el usuario) y A2/A3 queda ligado al ángulo del campo; en un polvo no cuentan las razones
        estado["orientado"] = ef["orientado"]
        cb_polvo.config(state=tk.DISABLED if ef["orientado"] else tk.NORMAL)
        var_polvo.set(False if ef["orientado"] else estado["polvo"])
        estado_razones = tk.DISABLED if ef["isotropico"] else tk.NORMAL
        s_sextete.config(state=estado_razones)
        s_doblete.config(state=estado_razones)
        if ef["orientado"]:
            r = round(razon_sextete(var_ang_campo.get()), 2)
            if abs(var_sextete.get() - r) > 0.005:
                var_sextete.set(r)

    def texto_info(p, ef):
        # Ángulo del campo con la normal de la muestra (el externo en modo físico), como en Java
        angulo_campo = var_ang_campo.get() if fisico else var_theta.get()
        con_normal = abs(angulo_campo - var_ang_mues.get())
        con_plano = 90.0 - min(con_normal, 180.0 - con_normal)
        muestra = (f"Campo–muestra {con_normal:.1f}° (normal), {con_plano:.1f}° (plano)"
                   f" · Atravesado {p['espesor'] / 1000.0:.1f} µm")
        if ef is None:
            return muestra
        lineas = [f"f = {ef['f']:.3f} · IS Doppler 2º orden: {ef['sod']:+.3f} mm/s · "
                  f"B interno {ef['campo_interno']:.1f} T · B efectivo {ef['campo_efectivo']:.1f} T"]
        if ef["isotropico"]:
            orientacion = "Polvo: sextete 3 : 2 : 1, doblete 1 : 1"
        else:
            orientacion = f"θ campo {ef['theta']:.1f}° · β EFG {ef['beta']:.1f}° con el haz"
            if ef["orientado"]:
                orientacion += " · orientado por el campo externo"
        lineas += [orientacion, muestra]
        if not transicion_dipolar():
            lineas.append(f"{isotope_name} no es 1/2 → 3/2: las razones de áreas son orientativas")
        return "\n".join(lineas)

    def mostrar_info(texto_ajuste=None):
        lbl_info.config(text=estado["info"] if texto_ajuste is None else estado["info"] + "\n" + texto_ajuste)

    def actualizar_espectro():
        estado["pendiente"] = False
        p, ef = leer_parametros()
        if ef is not None:
            sincronizar_fisicos(ef)
        v, I = calcular_espectro(p)

        estado["velocidad"]  = v
        estado["intensidad"] = I
        estado["ajuste"]     = None

        linea.set_data(v, I)
        linea_fit.set_data([], [])
        ax.relim()
        ax.autoscale_view()
        canvas.draw_idle()
        estado["info"] = texto_info(p, ef)
        mostrar_info()

    # ------------------------------------------------------------------
    # Guardar espectro
    # ------------------------------------------------------------------
    def guardar_espectro():
        if estado["velocidad"] is None or estado["intensidad"] is None:
            messagebox.showwarning("Advertencia", "No hay datos para guardar.")
            return
        archivo = filedialog.asksaveasfilename(
            title="Guardar espectro",
            defaultextension=".txt",
            filetypes=[("Archivos de texto", "*.txt"), ("CSV", "*.csv"), ("Todos", "*.*")],
        )
        if not archivo:
            return
        try:
            v_arr = np.real(estado["velocidad"]).flatten().astype(float)
            i_arr = np.real(estado["intensidad"]).flatten().astype(float)
            if estado["ajuste"] is not None:
                f_arr = np.real(estado["ajuste"]).flatten().astype(float)
                if len(f_arr) != len(v_arr):
                    messagebox.showerror("Error", f"Dimensiones incompatibles: {len(f_arr)} vs {len(v_arr)}")
                    return
                datos = np.column_stack((v_arr, i_arr, f_arr))
                cabecera = "Velocidad (mm/s)\tTransmisión relativa\tAjuste"
            else:
                datos = np.column_stack((v_arr, i_arr))
                cabecera = "Velocidad (mm/s)\tTransmisión relativa"
            np.savetxt(archivo, datos, header=cabecera, delimiter="\t", comments="")
            messagebox.showinfo("Guardado Exitoso", f"Guardado en:\n{archivo}")
        except Exception as e:
            messagebox.showerror("Error al guardar", str(e))

    # ------------------------------------------------------------------
    # Ajuste
    # ------------------------------------------------------------------
    def realizar_ajuste():
        if estado["velocidad"] is None or estado["intensidad"] is None:
            return

        # 1. Punto de partida: los valores actuales (en modo físico, ya traducidos), con un solo sitio
        p, _ = leer_parametros()
        site = crear_sitio(p, p["quadrupole"], 1.0)

        # 2. Parámetros que Nexus puede mover durante el ajuste
        site.isomer.fit = True
        site.magnetic_field.fit = True
        site.quadrupole.fit = True
        site.broadening.fit = True

        exp = crear_experimento(p, [site])

        # 3. Ejecutar el ajuste en otro hilo para no congelar la ventana.
        # Tkinter solo se toca desde el hilo principal, que consulta el resultado con after().
        velocidad = estado["velocidad"]
        spectrum = nx.MoessbauerSpectrum(experiment=exp,
                                         velocity=velocidad,
                                         intensity_data=estado["intensidad"])
        resultado = {}

        def ajustar():
            try:
                nx.Fit(measurements=[spectrum]).Evaluate()
                resultado["fit"] = np.array(spectrum.result, dtype=float).copy()
            except Exception as e:
                resultado["error"] = e

        def comprobar():
            if hilo.is_alive():
                ventana.after(100, comprobar)
                return
            btn_ajustar.config(state=tk.NORMAL, text="Realizar Ajuste")
            if "error" in resultado:
                messagebox.showerror("Error de Ajuste", f"El ajuste falló:\n{resultado['error']}")
                return
            # Si se movió un slider durante el ajuste, el resultado ya no corresponde a los datos mostrados
            if velocidad is not estado["velocidad"]:
                return
            estado["ajuste"] = resultado["fit"]
            linea_fit.set_data(estado["velocidad"], estado["ajuste"])
            ax.relim()
            ax.autoscale_view()
            canvas.draw_idle()
            # Nexus deja en el sitio los valores ajustados. En modo físico el IS incluye
            # el Doppler de segundo orden y B es el campo efectivo.
            nombre_is = "IS (con Doppler 2º orden)" if fisico else "IS"
            nombre_b = "B efectivo" if fisico else "B"
            mostrar_info(f"Ajuste: {nombre_is} {site.isomer.value:.3f} mm/s · {nombre_b} {site.magnetic_field.value:.2f} T · "
                         f"QS {site.quadrupole.value:.3f} mm/s · Broadening {site.broadening.value:.3f}")

        btn_ajustar.config(state=tk.DISABLED, text="Ajustando...")
        hilo = threading.Thread(target=ajustar, daemon=True)
        hilo.start()
        ventana.after(100, comprobar)

    btn_guardar = tk.Button(barra, text="Guardar espectro", command=guardar_espectro)
    btn_guardar.pack(side=tk.LEFT, padx=5)
    btn_ajustar = tk.Button(barra, text="Realizar Ajuste", command=realizar_ajuste, bg="lightblue")
    btn_ajustar.pack(side=tk.LEFT, padx=5)
    lbl_info = tk.Label(barra, justify=tk.LEFT, anchor="w")
    lbl_info.pack(side=tk.LEFT, padx=10, fill=tk.X, expand=True)

    actualizar_espectro()
    ventana.mainloop()
