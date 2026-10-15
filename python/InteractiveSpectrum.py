import os
os.environ['LC_ALL'] = 'C'
os.environ['LC_NUMERIC'] = 'C'
os.environ['LANG'] = 'C'

import locale
locale.setlocale(locale.LC_ALL, 'C')

import sys
import threading
import tkinter as tk
from tkinter import filedialog, messagebox
import numpy as np
import matplotlib.pyplot as plt
from matplotlib.backends.backend_tkagg import FigureCanvasTkAgg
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
# Argumentos desde Java
# ----------------------------------------------------------------------
material_name = sys.argv[1] if len(sys.argv) > 1 else "Fe"
isotope_name  = sys.argv[2] if len(sys.argv) > 2 else "Fe57"
# Intervalo de velocidades elegido en la ventana principal; el eje X queda fijo en él
vel_min = float(sys.argv[3]) if len(sys.argv) > 3 else -10.0
vel_max = float(sys.argv[4]) if len(sys.argv) > 4 else 10.0
log(f"Argumentos -> material: {material_name} | isotopo: {isotope_name} | velocidad: {vel_min} a {vel_max} mm/s")

material_base = getattr(nx.lib.material, material_name)
isotope_obj   = getattr(nx.lib.moessbauer, isotope_name)
log(f"Material base: {material_base}")
log(f"Isótopo base: {isotope_obj}")

# ----------------------------------------------------------------------
# Constantes
# ----------------------------------------------------------------------
SEED = 42
NUM_CANALES = 512
_drift_freq = 1.0 / NUM_CANALES

haz = nx.Beam(polarization=0)
velocidades = np.linspace(vel_min, vel_max, NUM_CANALES)

# Variables globales para el guardado / ajuste
current_velocity  = None
current_intensity = None
current_fit       = None

# ----------------------------------------------------------------------
# Cálculo del espectro
# ----------------------------------------------------------------------
def calcular_espectro(params):
    # 1. Material fresco a partir del de biblioteca
    material = nx.Material.Template(material_base)

    # 2. Sitios hiperfinos (distribución gaussiana de QS)
    num_sitios = 5
    qs_central = params["quadrupole"]
    sigma_qs   = params["qs_sigma"]

    sitios = []
    if sigma_qs < 0.001:
        sitios.append(nx.Hyperfine(
            isomer=params["isomer_shift"],
            magnetic_field=params["magnetic_field"],
            magnetic_theta=params["magnetic_theta"],
            magnetic_phi=params["magnetic_phi"],
            quadrupole=qs_central,
            quadrupole_alpha=params["quadrupole_alpha"],
            quadrupole_beta=params["quadrupole_beta"],
            quadrupole_gamma=params["quadrupole_gamma"],
            quadrupole_asymmetry=params["quadrupole_asymmetry"],
            isotropic=params["isotropic"],
            broadening=params["broadening"],
            weight=1.0,
        ))
    else:
        qs_vals = np.linspace(qs_central - 2*sigma_qs, qs_central + 2*sigma_qs, num_sitios)
        pesos = np.exp(-0.5 * ((qs_vals - qs_central) / sigma_qs)**2)
        pesos = pesos / np.sum(pesos)
        for qs_val, peso in zip(qs_vals, pesos):
            sitios.append(nx.Hyperfine(
                isomer=params["isomer_shift"],
                magnetic_field=params["magnetic_field"],
                magnetic_theta=params["magnetic_theta"],
                magnetic_phi=params["magnetic_phi"],
                quadrupole=qs_val,
                quadrupole_alpha=params["quadrupole_alpha"],
                quadrupole_beta=params["quadrupole_beta"],
                quadrupole_gamma=params["quadrupole_gamma"],
                quadrupole_asymmetry=params["quadrupole_asymmetry"],
                isotropic=params["isotropic"],
                broadening=params["broadening"],
                weight=peso,
            ))

    material.hyperfine_sites = sitios
    material.lamb_moessbauer = params["lamb_moessbauer"]

    # 3. Cadena fresca: capa -> muestra -> experimento -> espectro
    capa    = nx.Layer(material=material, thickness=3000)
    muestra = nx.Sample(layers=[capa])
    exp     = nx.Experiment(beam=haz, objects=[muestra], isotope=isotope_obj)
    espectro = nx.MoessbauerSpectrum(experiment=exp, velocity=velocidades, id="Interactive")

    intensidad_ideal = np.real(np.array(espectro.Calculate())).flatten()
    log(f"QS central={qs_central:.3f} sigma={sigma_qs:.3f} | I min={intensidad_ideal.min():.4f} max={intensidad_ideal.max():.4f}")

    # 4. No linealidad Doppler
    coeff  = params["nonlinear_coeff"]
    v_dist = velocidades + coeff * velocidades**3
    I_dist = np.interp(v_dist, velocidades, intensidad_ideal)

    # 5. Artefactos experimentales (semilla fija)
    np.random.seed(SEED)
    canal_eff  = 1.0 + params["canal_sigma"] * np.random.randn(NUM_CANALES)
    drift_fact = 1.0 + params["drift_amplitud"] * np.sin(2*np.pi*_drift_freq*np.arange(NUM_CANALES))

    # 6. Efecto geométrico
    factor_geo = 1.0 - params["geometric_smearing"] * (v_dist**2)

    # 7. Cuentas y ruido
    N0 = params["source_counts"]
    B  = params["background"]
    expected = (N0 * I_dist) * factor_geo * canal_eff * drift_fact + B
    conteos  = np.random.poisson(expected)
    transmision = conteos / (N0 + B)
    transmision += np.random.normal(0, params["inst_noise"], size=len(velocidades))

    return v_dist, transmision

# ----------------------------------------------------------------------
# Lectura de sliders y refresco
# ----------------------------------------------------------------------
def actualizar_espectro(*args):
    p = {
        "isomer_shift":         var_isomer.get(),
        "magnetic_field":       var_Bhf.get(),
        "magnetic_theta":       var_theta.get(),
        "magnetic_phi":         var_phi.get(),
        "quadrupole":           var_QS.get(),
        "qs_sigma":             var_qs_sigma.get(),
        "quadrupole_alpha":     var_alpha.get(),
        "quadrupole_beta":      var_beta.get(),
        "quadrupole_gamma":     var_gamma.get(),
        "quadrupole_asymmetry": var_asym.get(),
        "lamb_moessbauer":      var_lamb.get(),
        "broadening":           var_broad.get(),
        "isotropic":            var_iso.get(),
        "source_counts":        var_counts.get(),
        "background":           var_bg.get(),
        "inst_noise":           var_inst.get(),
        "canal_sigma":          var_canal.get(),
        "drift_amplitud":       var_drift.get(),
        "nonlinear_coeff":      var_nonlin.get(),
        "geometric_smearing":   var_geo.get(),
    }
    v, I = calcular_espectro(p)

    global current_velocity, current_intensity, current_fit
    current_velocity  = v
    current_intensity = I
    current_fit       = None

    linea.set_data(v, I)
    linea_fit.set_data([], [])
    ax.relim()
    ax.autoscale_view()
    canvas.draw_idle()

# ----------------------------------------------------------------------
# Guardar espectro
# ----------------------------------------------------------------------
def guardar_espectro():
    if current_velocity is None or current_intensity is None:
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
        v_arr = np.real(current_velocity).flatten().astype(float)
        i_arr = np.real(current_intensity).flatten().astype(float)
        if current_fit is not None:
            f_arr = np.real(current_fit).flatten().astype(float)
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

# ----------------------------------------------------------------------
# Ajuste
# ----------------------------------------------------------------------
def realizar_ajuste():
    if current_velocity is None or current_intensity is None:
        return

    material = nx.Material.Template(material_base)

    # 1. Punto de partida: los valores actuales de los sliders, incluidos ángulos y el flag Isotropic
    site = nx.Hyperfine(
        isomer = var_isomer.get(),
        magnetic_field = var_Bhf.get(),
        magnetic_theta = var_theta.get(),
        magnetic_phi = var_phi.get(),
        quadrupole = var_QS.get(),
        quadrupole_alpha = var_alpha.get(),
        quadrupole_beta = var_beta.get(),
        quadrupole_gamma = var_gamma.get(),
        quadrupole_asymmetry = var_asym.get(),
        isotropic = var_iso.get(),
        broadening = var_broad.get(),
        weight = 1.0
    )

    # 2. Parámetros que Nexus puede mover durante el ajuste
    site.isomer.fit = True
    site.magnetic_field.fit = True
    site.quadrupole.fit = True
    site.broadening.fit = True

    material.hyperfine_sites = [site]
    material.lamb_moessbauer = var_lamb.get()

    capa    = nx.Layer(material=material, thickness=3000)
    muestra = nx.Sample(layers=[capa])
    exp     = nx.Experiment(beam=haz, objects=[muestra], isotope=isotope_obj)

    # 3. Ejecutar el ajuste en otro hilo para no congelar la ventana.
    # Tkinter solo se toca desde el hilo principal, que consulta el resultado con after().
    velocidad = current_velocity
    spectrum = nx.MoessbauerSpectrum(experiment=exp,
                                     velocity=velocidad,
                                     intensity_data=current_intensity)
    resultado = {}

    def ajustar():
        try:
            nx.Fit(measurements=[spectrum]).Evaluate()
            resultado["fit"] = np.array(spectrum.result, dtype=float).copy()
        except Exception as e:
            resultado["error"] = e

    def comprobar():
        global current_fit
        if hilo.is_alive():
            ventana.after(100, comprobar)
            return
        btn_ajustar.config(state=tk.NORMAL, text="Realizar Ajuste")
        if "error" in resultado:
            messagebox.showerror("Error de Ajuste", f"El ajuste falló:\n{resultado['error']}")
            return
        # Si se movió un slider durante el ajuste, el resultado ya no corresponde a los datos mostrados
        if velocidad is not current_velocity:
            return
        current_fit = resultado["fit"]
        linea_fit.set_data(current_velocity, current_fit)
        ax.relim()
        ax.autoscale_view()
        canvas.draw_idle()

    btn_ajustar.config(state=tk.DISABLED, text="Ajustando...")
    hilo = threading.Thread(target=ajustar, daemon=True)
    hilo.start()
    ventana.after(100, comprobar)

# ----------------------------------------------------------------------
# Interfaz Tkinter
# ----------------------------------------------------------------------
ventana = tk.Tk()
# 1100x850 o menos si la pantalla es pequeña (se reservan ~80 px para la barra de tareas y el título)
ancho = min(1100, ventana.winfo_screenwidth())
alto = min(850, ventana.winfo_screenheight() - 80)
ventana.geometry(f"{ancho}x{alto}+{(ventana.winfo_screenwidth() - ancho) // 2}+0")
ventana.title(f"Espectro Mössbauer – {material_name} / {isotope_name}")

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
panel = tk.LabelFrame(ventana, text="Parámetros Hiperfinos y Experimentales",
                      padx=10, pady=4)
panel.pack(side=tk.BOTTOM, fill=tk.X, padx=10, pady=5)

canvas = FigureCanvasTkAgg(fig, master=ventana)
canvas.get_tk_widget().pack(side=tk.TOP, fill=tk.BOTH, expand=True)

# Variables Tkinter
var_isomer   = tk.DoubleVar(value=0.35)
var_Bhf      = tk.DoubleVar(value=0.0)
var_theta    = tk.DoubleVar(value=0.0)
var_phi      = tk.DoubleVar(value=0.0)
var_QS       = tk.DoubleVar(value=0.8)
var_qs_sigma = tk.DoubleVar(value=0.05)
var_alpha    = tk.DoubleVar(value=0.0)
var_beta     = tk.DoubleVar(value=0.0)
var_gamma    = tk.DoubleVar(value=0.0)
var_asym     = tk.DoubleVar(value=0.0)
var_lamb     = tk.DoubleVar(value=0.75)
var_broad    = tk.DoubleVar(value=1.0)   # Nexus exige >= 1
var_iso      = tk.BooleanVar(value=False)
var_counts   = tk.DoubleVar(value=100000)
var_bg       = tk.DoubleVar(value=2000)
var_inst     = tk.DoubleVar(value=0.0)
var_canal    = tk.DoubleVar(value=0.01)
var_drift    = tk.DoubleVar(value=0.01)
var_nonlin   = tk.DoubleVar(value=0.0002)
var_geo      = tk.DoubleVar(value=0.0005)

def agregar_slider(fila, col, texto, variable, desde, hasta, res=0.01, long=180):
    tk.Label(panel, text=texto).grid(row=fila, column=col, sticky="w", padx=5, pady=0)
    # width=10 (grosor de la barra) y pady=0 para que el panel quepa en pantallas de 768 px
    s = tk.Scale(panel, variable=variable, from_=desde, to=hasta,
                 resolution=res, orient=tk.HORIZONTAL, length=long, width=10,
                 command=actualizar_espectro)
    s.grid(row=fila, column=col+1, sticky="we", padx=5, pady=0)

# Columna izquierda (Nexus espera todos los ángulos en grados)
agregar_slider(0, 0, "Isomer shift (mm/s)", var_isomer, -1.0, 2.0)
agregar_slider(1, 0, "Magnetic field (T)", var_Bhf, 0.0, 55.0)
agregar_slider(2, 0, "Magnetic θ (°)",     var_theta, 0.0, 180.0, 0.5)
agregar_slider(3, 0, "Magnetic φ (°)",     var_phi,   0.0, 360.0, 0.5)
agregar_slider(4, 0, "Quadrupole (mm/s)",  var_QS,    0.0, 4.0)
agregar_slider(5, 0, "QS Sigma",           var_qs_sigma, 0.0, 0.5, 0.01)

# Columna central
agregar_slider(0, 2, "Quadrupole α (°)",   var_alpha, 0.0, 360.0, 0.5)
agregar_slider(1, 2, "Quadrupole β (°)",   var_beta,  0.0, 180.0, 0.5)
agregar_slider(2, 2, "Quadrupole γ (°)",   var_gamma, 0.0, 360.0, 0.5)
agregar_slider(3, 2, "Asymmetry (η)",      var_asym,  0.0, 1.0)
agregar_slider(4, 2, "Lamb-Mössbauer",     var_lamb,  0.0, 1.0)
agregar_slider(5, 2, "Broadening (mm/s)",  var_broad, 1.0, 5.0, 0.01)

cb_iso = tk.Checkbutton(panel, text="Isotropic", variable=var_iso,
                        command=actualizar_espectro)
cb_iso.grid(row=6, column=2, sticky="w", padx=5, pady=0)

# Columna derecha
tk.Label(panel, text="--- Efectos Experimentales ---").grid(
    row=0, column=4, columnspan=2, pady=5)
agregar_slider(1, 4, "Source counts",   var_counts, 1000, 1000000, 1000)
agregar_slider(2, 4, "Background",      var_bg,     0, 20000, 100)
agregar_slider(3, 4, "Inst. noise",     var_inst,   0.0, 0.05, 0.001)
agregar_slider(4, 4, "Canal σ",         var_canal,  0.0, 0.05, 0.001)
agregar_slider(5, 4, "Drift amplitud",  var_drift,  0.0, 0.05, 0.001)
agregar_slider(6, 4, "No linealidad",   var_nonlin, 0.0, 0.002, 0.0001)
agregar_slider(7, 4, "Efecto Geométrico", var_geo,  0.0, 0.005, 0.0001)

panel.columnconfigure(1, weight=1)
panel.columnconfigure(3, weight=1)
panel.columnconfigure(5, weight=1)

btn_guardar = tk.Button(panel, text="Guardar espectro", command=guardar_espectro)
# Los botones van en el hueco bajo las columnas izquierda y central, así no añaden otra fila
btn_guardar.grid(row=7, column=0, columnspan=2, pady=2, padx=5, sticky="ew")

btn_ajustar = tk.Button(panel, text="Realizar Ajuste", command=realizar_ajuste,
                        bg="lightblue")
btn_ajustar.grid(row=7, column=2, columnspan=2, pady=2, padx=5, sticky="ew")

actualizar_espectro()
ventana.mainloop()