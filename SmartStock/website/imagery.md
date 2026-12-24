# Deckers storefront imagery

The homepage and service pages select original product and custom-item
photos from the current store with [shopPhotos.tsx](src/shopPhotos.tsx).
Department links group three different products from that department in
one collage. Only in-stock products with photos are eligible. The original
department artwork appears if the mix is incomplete or a photo fails to load.
The collages, service covers and the supplies and custom banners use the store
image route. The paper backgrounds and accent marks are page styling.
An unprinted shirt or polo illustrates a garment that can be personalised.
Completed work only appears as a project when the store publishes it.
The editorial images below remain available when a store lacks appropriate
pictures. They are never substituted for an individual product photo.

The editorial images below were generated with the built-in OpenAI ImageGen tool. The project uses optimised JPEGs in [src/imagery](src/imagery/). They illustrate the departments and techniques. Product photos, store branding, campaign settings and customer project galleries still come from the store. The loopback preview reuses the editorial photos with synthetic inventory for layout testing.

## Embroidery and engraving options

[service-options.jpg](src/imagery/service-options.jpg) is one 3 × 2 ImageGen
illustration. The top row shows an embroidered polo, a customer’s shirt and
a stitched tote on fabric. The bottom row shows a plaque, a keepsake box
and a sketch beside an engraved tag. The choice buttons crop one square
each using [serviceGuide.css](src/serviceGuide.css). These examples stay
separate from catalogue photos, shirt colour previews and completed projects.

## Custom item covers

The Awards & Plaques illustration uses the store's heart, blue flame and curved
plaque shapes as references for two full-colour prints and a frosted engraving.
Accessories includes the round phone grip. Home & Decor includes both slate
shapes and a puzzle.
The seven generated `custom-*.jpg` covers illustrate a range of personalised
products in each homepage group. The store catalogue supplies the group
descriptions, listings and individual product photos. The covers are examples
and do not indicate stock or completed customer orders.

## Business & Branding

[business.jpg](src/imagery/business.jpg) shows how one sample sun and wave
design looks on a polo, coffee mug, mouse pad, billbook and business cards.
The mint space on the left is reserved for the live headline and links.
[printing.jpg](src/imagery/printing.jpg) contains four service illustrations
in reading order. The two upper images show a wide banner and billbooks.
The lower images show business cards and packaging labels. The page displays
each quadrant separately, including in the corresponding service header.
These samples illustrate print formats and do not represent customer work.
Individual items use the current store's published images or garment preview.

The storefront serves [Outfit](https://raw.githubusercontent.com/google/fonts/main/ofl/outfit/METADATA.pb) and [DM Sans](https://raw.githubusercontent.com/google/fonts/main/ofl/dmsans/METADATA.pb) locally. Their SIL Open Font Licenses are included with the fonts in [public/fonts](public/fonts/).

## Image prompts

### [hero.jpg](src/imagery/hero.jpg)

```text
Create a single premium photographic retail banner BACKGROUND ASSET, ultra wide horizontal 3:1, 3072x1024 or closest. No text, no logo, no borders, no people, no UI. A super cheerful real studio product photograph for a colorful stationery, art and school supplies shop. Seamless soft light lilac / pale lavender studio tabletop background, completely even, edge to edge, no horizon. Absolutely nothing in the LEFT 44% of the image except smooth light lavender negative space, reserved for copy added later. Compose one striking, bold, densely styled, diagonally playful, realistic flat lay of stationery entirely on the RIGHT 56%. Overhead shot. Hero objects: at center RIGHT, a beautiful vivid saturated tangerine-orange, wirebound spiral school notebook with fully blank finely textured matte cover (no lines or lettering) set at a jaunty angle on top of a slightly offset violet notebook, a nice sleek blue pen resting diagonally across it; at upper right a warm yellow mesh pencil cup full of sharpened rainbow colored pencils, spilling out on its side. At bottom far right a painter's white watercolor palette of exquisite fresh bright assorted paint pans and two wooden brushes. Aqua mint scissors, rich yellow ruler with tick marks, a couple of pink and turquoise highlighters, a roll of colorful washi tape, colorful binder clips and small metal paper clips scattered around that cluster. Some of the peripheral objects crop off the right, top, or bottom frame edges for an intentionally designed still life, while the orange notebook remains prominent. Crisp gorgeous daylight from top left and realistic soft directional shadows, beautiful textures, very clean styling, strong contemporary bold saturated candy colors and fine details. Add just two small sets of white freehand marker doodles (three little radiating strokes by the upper left of the notebook, a small four point star sparkle lower right) on the lavender surface around the props, keeping left 44% entirely empty. Contemporary art-directed stationery store editorial product photography, tactile, dimensional, premium, not a render, not illustration. No words or symbols on the products.
```

### [hero-custom.jpg](src/imagery/hero-custom.jpg)

```text
Create a single premium photographic background asset for a custom printing and embroidery shop website, ultra wide, panoramic 3:1 horizontal banner. No text, no letters, no watermarks, no UI, no people or hands. The entire frame is a seamless smooth light peach-colored studio surface with soft directional sunlight from top left, no horizon. The left 47% MUST be completely empty untouched light peach background as space for a headline to be added later. Arrange a bold, dynamic diagonal overhead flat lay, an artistic cluster filling ONLY THE RIGHT HALF. A beautiful white folded T-shirt bearing a large cheerful retro screen printed tropical sunset with orange sun and turquoise ocean wave, bold royal blue and hot pink, no words. A dark teal cotton baseball cap with a red island hibiscus flower in thick detailed raised embroidery on its front, brim down, overlapping the right of the T-shirt. A glossy white ceramic mug printed with colorful illustrations of a toucan, flowers and teal jungle leaves lies on its side, plus a pair of little wooden coasters with delicate brown linework laser engraving of tropical foliage. Spools of orange, cyan and pink thread with stray threads and two small blank color swatch samples as accents along the edges. Keep the subjects very closely grouped and LARGE; some items may be cropped at the right, top and bottom. Add two tiny sets of loose white hand-drawn marker sparkle and ray doodles around the group of products, on the peach surface only. Premium authentic Guyanese craft studio art direction, rich saturated colors, crisp details and tactile realistic textures, editorial lifestyle photography. Products large enough to read on a phone.
```

### [stationery.jpg](src/imagery/stationery.jpg)

```text
One ultra polished photorealistic studio product photo for a premium stationery shop category, horizontal aspect ratio 4:3. No text, no letters, no numbers, no logos or branding, no people, no UI, no collage. Flat lay from directly above of two small stacked A5 spiral notebooks with matte blank unmarked covers, top one bright periwinkle blue with a silver spiral and elastic, one vivid sky-blue-green below, playfully tilted off axis. Three lovely colorful ballpoint pens resting on top at a diagonal, two little bright yellow binder clips and a couple of stray paper clips next to the notebooks. Keep the notebook cover unprinted. The objects as a whole are isolated at the CENTER of the photo and fill approximately 72% of the width and 78% of the height, on a smooth solid very pale pastel powder sky blue studio background that continues across the entire frame. Crisp natural light from upper left, short soft real shadows ground the products on the surface. Bright rich colors, playful but sophisticated art direction, very high detail and tactile textures. Purely a photographic still life for a contemporary retail store.
```

### [crafts.jpg](src/imagery/crafts.jpg)

```text
One ultra polished photorealistic studio product photo for a premium stationery shop category, horizontal aspect ratio 4:3. No text, no letters, no numbers, no logos or branding, no people, no UI, no collage. Flat lay from directly above of an artist's open rectangular white watercolor palette with two rows of eight vibrant rainbow color paint pans at a playful diagonal, with three premium artist paintbrushes with wooden handles and golden ferrules on top. Two little open bright paint pots next to it and a very few specks of real paint on the surface. The objects as a whole are isolated at the CENTER of the photo and fill approximately 72% of the width and 78% of the height, on a smooth solid very pale pastel peach/apricot studio background that continues across the entire frame. Crisp natural light from upper left, short soft real shadows ground the products on the surface. Bright rich colors, playful but sophisticated art direction, very high detail and tactile textures. Purely a photographic still life for a contemporary retail store.
```

### [school.jpg](src/imagery/school.jpg)

```text
One ultra polished photorealistic studio product photo for a premium stationery shop category, horizontal aspect ratio 4:3. No text, no letters, no numbers, no logos or branding, no people, no UI, no collage. A classic vivid golden yellow canvas school backpack with a front zipper pocket and dark blue zippers, upright at a three-quarter angle slightly turned to the left. Two small closed turquoise and lilac school exercise books stacked on the ground next to it on the left, with a red pencil. No patches, no words, no brand. Slightly overhead, shot at a low three quarter angle. The objects as a whole are isolated at the CENTER of the photo and fill approximately 72% of the width and 78% of the height, on a smooth solid very pale pastel mint green studio background that continues across the entire frame. Crisp natural light from upper left, short soft real shadows ground the products on the surface. Bright rich colors, playful but sophisticated art direction, very high detail and tactile textures. Purely a photographic still life for a contemporary retail store.
```

### [office.jpg](src/imagery/office.jpg)

```text
One ultra polished photorealistic studio product photo for a premium stationery shop category, horizontal aspect ratio 4:3. No text, no letters, no numbers, no logos or branding, no people, no UI, no collage. A neatly arranged small group of chunky upright lever arch ring binders with round silver finger holes and blank white paper labels on their spines, in deep purple and lilac, slightly leaning. A small matching lavender and black stapler and two little black binder clips next to them. Low three-quarter view, premium office supplies, no other objects. The objects as a whole are isolated at the CENTER of the photo and fill approximately 72% of the width and 78% of the height, on a smooth solid very pale pastel blush pink studio background that continues across the entire frame. Crisp natural light from upper left, short soft real shadows ground the products on the surface. Bright rich colors, playful but sophisticated art direction, very high detail and tactile textures. Purely a photographic still life for a contemporary retail store.
```

### [shirts.jpg](src/imagery/shirts.jpg)

```text
One ultra polished photorealistic studio product photo for a premium stationery shop category, horizontal aspect ratio 4:3. No text, no letters, no numbers, no logos or branding, no people, no UI, no collage. A white cotton T-shirt with folded sleeves, folded neatly so collar and chest print are visible. The chest print is an absolutely gorgeous, striking, retro surf graphic illustration of an orange sun with gold rays rising over deep turquoise and aquamarine waves, and two palm tree silhouettes in dark navy. Graphic only, NO words. Place tee on top of two other neatly folded shirts, one saturated turquoise and one vivid tangerine, each offset slightly to show its color. Stack is rotated at a charming diagonal. High overhead angle, clear fabric texture. No props. The objects as a whole are isolated at the CENTER of the photo and fill approximately 72% of the width and 78% of the height, on a smooth solid very pale pastel butter yellow studio background that continues across the entire frame. Crisp natural light from upper left, short soft real shadows ground the products on the surface. Bright rich colors, playful but sophisticated art direction, very high detail and tactile textures. Purely a photographic still life for a contemporary retail store.
```

### [embroidery.jpg](src/imagery/embroidery.jpg)

```text
One ultra polished photorealistic studio product photo for a premium stationery shop category, horizontal aspect ratio 4:3. No text, no letters, no numbers, no logos or branding, no people, no UI, no collage. A single beautifully embroidered dark teal cotton baseball cap, rounded visor pointing towards the lower left. Complex but simple enough to be instantly legible machine-embroidered emblem of a vibrant red and orange tropical hibiscus flower with green leaves and pale yellow edging, raised threads with visible satin stitching, on the front. A pair of vibrant red and bright orange thread spools to the right with just a little loose thread. No letters. Low three-quarter angle. The objects as a whole are isolated at the CENTER of the photo and fill approximately 72% of the width and 78% of the height, on a smooth solid very pale pastel warm light coral-peach studio background that continues across the entire frame. Crisp natural light from upper left, short soft real shadows ground the products on the surface. Bright rich colors, playful but sophisticated art direction, very high detail and tactile textures. Purely a photographic still life for a contemporary retail store.
```

### [laser.jpg](src/imagery/laser.jpg)

```text
One ultra polished photorealistic studio product photo for a premium stationery shop category, horizontal aspect ratio 4:3. No text, no letters, no numbers, no logos or branding, no people, no UI, no collage. An elegant light honey coloured beechwood round laser-engraved coaster set in a round slotted wood holder with three coasters in it at the rear, plus one round coaster leaning against the holder, intricately engraved with a beautifully detailed tropical hummingbird hovering over a flower. Dark brown fine etched laser lines with wood grain clearly visible. No ink or color on the wood. Slightly overhead three-quarter view. The objects as a whole are isolated at the CENTER of the photo and fill approximately 72% of the width and 78% of the height, on a smooth solid very pale pastel light turquoise studio background that continues across the entire frame. Crisp natural light from upper left, short soft real shadows ground the products on the surface. Bright rich colors, playful but sophisticated art direction, very high detail and tactile textures. Purely a photographic still life for a contemporary retail store.
```

### [sublimation.jpg](src/imagery/sublimation.jpg)

```text
One ultra polished photorealistic studio product photo for a premium stationery shop category, horizontal aspect ratio 4:3. No text, no letters, no numbers, no logos or branding, no people, no UI, no collage. A pair of sublimation-printed glossy white ceramic mugs at a jaunty three-quarter angle with beautiful, vivid illustrated tropical toucans, orange and hot pink hibiscus flowers and teal jungle leaves printed on white, one mug has a pink handle and interior, and one a teal handle and interior. Mugs perfectly upright, one slightly behind the other. Clearly legible beautiful high-resolution illustration. No props. The objects as a whole are isolated at the CENTER of the photo and fill approximately 72% of the width and 78% of the height, on a smooth solid very pale pastel periwinkle lavender studio background that continues across the entire frame. Crisp natural light from upper left, short soft real shadows ground the products on the surface. Bright rich colors, playful but sophisticated art direction, very high detail and tactile textures. Purely a photographic still life for a contemporary retail store.
```
