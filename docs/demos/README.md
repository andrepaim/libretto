# Libretto screenshots

The [main README](../../README.md) follows John Greenman’s recording of Mark Twain’s *The Mysterious Stranger* from the shelf to Chapter 2. Select any screenshot to see it at full resolution.

## From Home to the reader

<p align="center">
  <a href="library.png"><img src="library.png" width="46%" alt="Home shows Continue listening, Read-along ready and Available for read-along."></a>&emsp;<a href="player.png"><img src="player.png" width="46%" alt="The player shows the recording’s cover, whole-book progress and the Chapter 2 slider."></a>
</p>

**Home** shows a sample library with three installed texts. **Now playing** shows 11:39 in Part 2, with 3:26:06 left in the book at normal speed.

<p align="center">
  <a href="read-along.png"><img src="read-along.png" width="46%" alt="The reader follows the sentence beginning “It is a good family”."></a>&emsp;<a href="notable-passages.png"><img src="notable-passages.png" width="46%" alt="Notable passages shows three editor selections up to the same listening position."></a>
</p>

**Read along** marks the spoken sentence in blue. The dotted underlines open character cards. **Notable passages** shows sentences selected when preparing the edition. To hear this passage, [follow the steps for the Twain preview](../../README.md#follow-the-passage-in-the-screenshots). The preview’s timing can change.

## Preparing the sample edition

The updated Twain preview includes the three editor selections shown here. We originally saved them in a separate copy for the screenshots. To reproduce them in the [desktop highlights tool](../book-packs.md#optional-literary-highlights), select recording 6581, uncheck both websites, leave AI off and paste these lines.

```text
our village was in the middle of that sleep
the tobacco glowed red
He made birds out of clay
```

Choose **Generate highlights**, check all three matches, then choose **Save selection** and **Download saved pack**. In the edition shown here, the matches expand to sentences 17, 90 and 123. The reader lists the most recent one first.

[![Desktop tool with three pasted quotations matched to the full sentences and their audio times.](prepare-highlights.png)](prepare-highlights.png)

## Companion examples

These examples from the earlier gallery use scripted replies at the same point in Chapter 2. No ChatGPT account or live request was used.

<p align="center">
  <a href="who-is-satan.png"><img src="who-is-satan.png" width="31%" alt="The character card shows Satan’s first mention and an example explanation."></a>
  <a href="story-so-far.png"><img src="story-so-far.png" width="31%" alt="The story so far recaps the boys’ meeting with the stranger."></a>
  <a href="ask-about-the-book.png"><img src="ask-about-the-book.png" width="31%" alt="An example answer to “Why do the boys trust Satan so easily?”"></a>
</p>

## Capture details

The four main images use the Android Compose screens from [alpha 16](https://github.com/andrepaim/libretto/tree/v0.1.0-alpha.16). They were rendered with Robolectric native graphics at API 35 in the dark theme, 390 × 746 dp at xxhdpi (1170 × 2238 pixels). The capture used a simulated player, the recording’s [published preview](https://github.com/andrepaim/libretto/releases/tag/read-along-v1), and LibriVox covers from the [app’s cover index](../../app/src/main/assets/covers.tsv). The desktop screenshot comes from the local preparation server in Chromium. The temporary capture harness and sample pack are outside the repository.

When refreshing the images, check that the chapter, elapsed time and time left agree across screens. Keep account details out of the images, label any sample content and check the rendered pages at phone and desktop widths.

The older light-theme files for *The Crocodile* and their capture tools document an earlier interface. The [emulator screenshot test](../../app/README.md#screenshots) covers the basic flow separately.
