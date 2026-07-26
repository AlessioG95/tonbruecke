# jump3r (LAME in Java) enthaelt eine Komfortklasse, die javax.sound.sampled
# benutzt. Das gibt es auf Android nicht; die Klasse wird auch nie geladen.
# Ohne diese Zeile bricht R8 den Bau mit "Missing classes detected" ab.
-dontwarn javax.sound.**

# Der Kodierer wird ueber Reflexion nicht angefasst, aber die LGPL erwartet,
# dass sich die Bibliothek austauschen laesst - also nicht verschleiern.
-keep class de.sciss.jump3r.mp3.** { *; }
-keep class de.sciss.jump3r.mpg.** { *; }
